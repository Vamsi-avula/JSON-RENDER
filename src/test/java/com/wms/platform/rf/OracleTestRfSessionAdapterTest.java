package com.wms.platform.rf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class OracleTestRfSessionAdapterTest {
    private static final String DIALOG = """
        {
          "htmlrfid": "synthetic-dialog-context",
          "clientid": 123,
          "type": "dialog",
          "content": {
            "dialog_type": "yesno",
            "required": true,
            "allow_cancel": true,
            "focus": true,
            "value": "",
            "dialog_message": "Another active session exists for same username. That session will end. Proceed?"
          }
        }
        """;
    private static final String MENU = """
        {
          "htmlrfid": "synthetic-menu-context",
          "clientid": 124,
          "type": "mainmenu",
          "content": {
            "page_content": [
              [{"type":"menu_button", "value":{"name":"Manufacturing","index":"1"}}],
              [{"type":"menu_button", "value":{"name":"Inbound","index":"2"}}],
              [{"type":"menu_button", "value":{"name":"Outbound","index":"3"}}],
              [{"type":"menu_button", "value":{"name":"Inventory","index":"4"}}],
              [{"type":"menu_button", "value":{"name":"RF Direct Allocation","index":"5"}}],
              [{"type":"entry","tag":"main-menu-choice","focus":true}]
            ]
          }
        }
        """;
    private static final String INBOUND_MENU = """
        {"htmlrfid":"synthetic-inbound-context","type":"mainmenu","content":{"page_content":[
          [{"type":"menu_button","value":{"name":"RMA Receiving","index":"2"}}],
          [{"type":"menu_button","value":{"name":"User Directed Putaway","index":"37"}}],
          [{"type":"menu_button","value":{"name":"Inbound Shipment Receiving","index":"52"}}],
          [{"type":"entry","tag":"main-menu-choice","focus":true}]
        ]}}
        """;
    private static final String LPN_PAGE = """
        {"htmlrfid":"synthetic-putaway-context","type":"page","content":{
          "headers":{"page_title":"User Directed Putaway"},
          "page_content":[[{"type":"label","value":"LPN:"}],[{"type":"entry","tag":"iblpn","focus":true}]]
        }}
        """;
    private static final String LOCATION_PAGE = """
        {"htmlrfid":"synthetic-location-context","type":"page","content":{
          "headers":{"page_title":"User Directed Putaway"},
          "page_content":[[{"type":"entry","tag":"locn-barcode","focus":true}]]
        }}
        """;

    private final ObjectMapper json = new ObjectMapper();
    private final List<WireRequest> requests = new CopyOnWriteArrayList<>();
    private final PutawayLocationScreen location = mock(PutawayLocationScreen.class);
    private final PutawayDispatchGuard guard = mock(PutawayDispatchGuard.class);
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void postsBasicAuthAndEmptyObjectThenWaitsForExplicitYes() throws Exception {
        var adapter = start(call -> ok(call == 1 ? DIALOG : MENU), Duration.ofSeconds(3));
        var store = new InMemoryRfSessionStore(256, 4);
        var service = new RfSessionService(adapter, store, Clock.systemUTC(), Duration.ofMinutes(15), guard);
        assertProblem(() -> service.open("someone-else", 1), 404, "CONNECTION_NOT_FOUND");
        assertThat(requests).isEmpty();

        var opened = service.open("operator", 1);
        var id = opened.session().sessionId();
        assertThat(opened.session().status()).isEqualTo("AWAITING_DIALOG_RESPONSE");
        assertThat(opened.screen().dialog().canRespond()).isTrue();
        assertThat(json.writeValueAsString(opened.screen()))
            .doesNotContain("htmlrfid", "clientid", "synthetic-dialog-context");
        assertThat(requests).containsExactly(new WireRequest("POST", "application/json", "application/json",
            "Basic dGVzdC1vcGVyYXRvcjp0ZXN0LXBhc3N3b3Jk", "{}"));
        assertProblem(() -> service.open("operator", 1), 409, "ORACLE_SESSION_ALREADY_OPEN");
        assertProblem(() -> service.confirmReplacement("someone-else", id, 1), 404, "SESSION_NOT_FOUND");
        assertProblem(() -> service.confirmReplacement("operator", id, 2), 409, "STALE_SCREEN");
        assertThat(requests).hasSize(1);

        var confirmed = service.confirmReplacement("operator", id, 1);
        assertThat(confirmed.session().sessionId()).isEqualTo(id);
        assertThat(confirmed.session().screenRevision()).isEqualTo(2);
        assertThat(confirmed.session().status()).isEqualTo("ACTIVE");
        assertThat(confirmed.screen().menuItems()).extracting(RfSessionAdapter.MenuItem::label)
            .containsExactly("Manufacturing", "Inbound", "Outbound", "Inventory", "RF Direct Allocation");
        assertThat(json.readTree(requests.get(1).body())).isEqualTo(json.readTree("""
            {"htmlrfid":"synthetic-dialog-context","keyboard_input":"","action_keys":"A","focus_tag":""}
            """));
        var stored = store.find(id, "operator", Instant.now()).orElseThrow().providerSession();
        assertThat(stored.providerHandle()).isEqualTo("synthetic-menu-context");
        assertThat(stored.clientId()).isEqualTo(124L);
        assertThat(stored.menuContext().focusedTag()).isEqualTo("main-menu-choice");
        assertThat(stored.menuContext().optionIndexes()).containsExactly("1", "2", "3", "4", "5");
        assertThat(stored.toString()).doesNotContain("synthetic-menu-context");
        assertProblem(() -> service.confirmReplacement("operator", id, 1), 409, "STALE_SCREEN");
        assertProblem(() -> service.confirmReplacement("operator", id, 2), 409, "ORACLE_CONFIRMATION_UNAVAILABLE");
        assertThat(requests).hasSize(2);
    }

    @Test
    void submitsBothPutawayEntriesWithTheCurrentHandleAndRejectsStaleReplay() throws Exception {
        var adapter = start(this::putawayReply, Duration.ofSeconds(3));
        var service = service(adapter);
        var id = service.open("operator", 1).session().sessionId();
        service.selectMenuItem("operator", id, 1, 2);
        service.selectMenuItem("operator", id, 2, 2);
        var lookup = service.submitPutawayEntry("operator", id, 3, " test-lpn ");
        assertThat(lookup.screen().putawayStep()).isEqualTo(RfSessionAdapter.PutawayStep.LOCATION);
        var returned = service.submitPutawayEntry("operator", id, 4, " test-bin ");
        assertThat(returned.screen().putawayStep()).isEqualTo(RfSessionAdapter.PutawayStep.LPN);
        assertThat(returned.screen().notice()).contains("returned to LPN entry");
        assertProblem(() -> service.submitPutawayEntry("operator", id, 4, "TEST-BIN"), 409, "STALE_SCREEN");
        assertThat(requests).hasSize(5);
        assertThat(json.readTree(requests.get(3).body())).isEqualTo(json.readTree("""
            {"htmlrfid":"synthetic-putaway-context","keyboard_input":"TEST-LPN","action_keys":"","focus_tag":"iblpn"}
            """));
        assertThat(json.readTree(requests.get(4).body())).isEqualTo(json.readTree("""
            {"htmlrfid":"synthetic-location-context","keyboard_input":"TEST-BIN","action_keys":"","focus_tag":"locn-barcode"}
            """));
        verify(guard).reserve(1L, id, 4);
        verify(guard).release(1L, id, 4);
    }

    @Test
    void retainsTheReservationWhenTheLocationResponseIsUnexpected() throws Exception {
        var adapter = start(call -> call == 5 ? ok(DIALOG) : putawayReply(call), Duration.ofSeconds(3));
        var service = service(adapter);
        var id = service.open("operator", 1).session().sessionId();
        service.selectMenuItem("operator", id, 1, 2);
        service.selectMenuItem("operator", id, 2, 2);
        service.submitPutawayEntry("operator", id, 3, "TEST-LPN");
        assertProblem(() -> service.submitPutawayEntry("operator", id, 4, "TEST-BIN"), 502, "ORACLE_OUTCOME_UNKNOWN");
        verify(guard).reserve(1L, id, 4);
        verify(guard, never()).release(1L, id, 4);
        when(guard.pending()).thenReturn(true);
        assertProblem(() -> service(adapter).open("operator", 1), 409, "ORACLE_RECOVERY_REQUIRED");
        assertThat(requests).hasSize(5);
    }

    @Test
    void navigatesUsingTheCurrentOracleChoiceAndRotatedHandle() throws Exception {
        var adapter = start(call -> ok(switch (call) {
            case 1 -> MENU.replace("\"index\":\"2\"", "\"index\":\"19\"");
            case 2 -> INBOUND_MENU;
            default -> LPN_PAGE;
        }), Duration.ofSeconds(3));
        var service = service(adapter);
        var id = service.open("operator", 1).session().sessionId();
        var inbound = service.selectMenuItem("operator", id, 1, 2);
        assertThat(inbound.screen().title()).isEqualTo("Inbound");
        assertThat(inbound.screen().menuItems()).extracting(RfSessionAdapter.MenuItem::choice)
            .containsExactly(null, 2, 3);
        assertProblem(() -> service.selectMenuItem("operator", id, 2, 1), 409, "MENU_CHOICE_UNAVAILABLE");
        var lpn = service.selectMenuItem("operator", id, 2, 2);
        assertThat(lpn.screen().responseType()).isEqualTo("SCREEN");
        assertThat(lpn.screen().configuration().path("type").asText()).isEqualTo("Page");
        assertThat(requests).hasSize(3);
        assertThat(json.readTree(requests.get(1).body())).isEqualTo(json.readTree("""
            {"htmlrfid":"synthetic-menu-context","keyboard_input":"19","action_keys":"","focus_tag":"main-menu-choice"}
            """));
        assertThat(json.readTree(requests.get(2).body())).isEqualTo(json.readTree("""
            {"htmlrfid":"synthetic-inbound-context","keyboard_input":"37","action_keys":"","focus_tag":"main-menu-choice"}
            """));
    }

    @Test
    void selectsReceivingUsingTheIndexFromTheCurrentMenu() throws Exception {
        String receivingPage = """
            {"htmlrfid":"synthetic-receiving-context","type":"page","content":{
              "headers":{"page_title":"Inbound Shipment Receiving"},
              "page_content":[[{"type":"entry","tag":"ibdock"}]]
            }}
            """;
        var adapter = start(call -> ok(switch (call) {
            case 1 -> MENU;
            case 2 -> INBOUND_MENU;
            default -> receivingPage;
        }), Duration.ofSeconds(3));
        var service = service(adapter);
        var id = service.open("operator", 1).session().sessionId();
        service.selectMenuItem("operator", id, 1, 2);
        var selected = service.selectMenuItem("operator", id, 2, 3).screen();
        assertThat(selected.title()).isEqualTo("Inbound Shipment Receiving");
        assertThat(selected.configuration().path("type").asText()).isEqualTo("Page");
        assertThat(json.readTree(requests.get(2).body()).path("keyboard_input").asText()).isEqualTo("52");
    }

    @Test
    void stopsWhenTheOracleMenuChoiceReturnsAnUnexpectedScreen() throws Exception {
        var adapter = start(call -> ok(switch (call) {
            case 1 -> MENU;
            case 2 -> INBOUND_MENU;
            default -> DIALOG;
        }), Duration.ofSeconds(3));
        var service = service(adapter);
        var id = service.open("operator", 1).session().sessionId();
        service.selectMenuItem("operator", id, 1, 2);
        assertProblem(() -> service.selectMenuItem("operator", id, 2, 2), 502, "ORACLE_OUTCOME_UNKNOWN");
        assertProblem(() -> service.selectMenuItem("operator", id, 2, 2), 409, "ORACLE_RECOVERY_REQUIRED");
        assertThat(requests).hasSize(3);
    }

    @Test
    void acceptsAnInitialMenuWithoutSendingAConfirmation() throws Exception {
        var adapter = start(call -> ok(MENU), Duration.ofSeconds(3));
        var opened = service(adapter).open("operator", 1);
        assertThat(opened.session().status()).isEqualTo("ACTIVE");
        assertThat(opened.screen().menuItems()).hasSize(5);
        assertThat(requests).hasSize(1);
    }

    @Test
    void distinguishesRejectedOracleCredentials() throws Exception {
        var adapter = start(call -> new Reply(401, "sensitive upstream diagnostic"), Duration.ofSeconds(3));
        assertProblem(() -> service(adapter).open("operator", 1), 502, "ORACLE_AUTH_REJECTED");
        assertThat(requests).hasSize(1);
    }

    @Test
    void preventsReplayAfterAnUncertainConfirmation() throws Exception {
        var adapter = start(call -> call == 1 ? ok(DIALOG) : new Reply(500, "upstream diagnostics"),
            Duration.ofSeconds(3));
        var service = service(adapter);
        var id = service.open("operator", 1).session().sessionId();
        assertProblem(() -> service.confirmReplacement("operator", id, 1), 502, "ORACLE_OUTCOME_UNKNOWN");
        assertThat(service.get("operator", id).status()).isEqualTo("RECOVERY_REQUIRED");
        assertThat(service.screen("operator", id).responseType()).isEqualTo("RECOVERY");
        assertProblem(() -> service.confirmReplacement("operator", id, 1), 409, "ORACLE_RECOVERY_REQUIRED");
        assertProblem(() -> service.open("operator", 1), 409, "ORACLE_RECOVERY_REQUIRED");
        assertThat(requests).hasSize(2);
    }

    @Test
    void timesOutAndDoesNotRetryStartup() throws Exception {
        var observed = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var adapter = start(call -> {
            observed.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return ok(MENU);
        }, Duration.ofSeconds(1));
        var service = service(adapter);
        try {
            assertProblem(() -> service.open("operator", 1), 504, "ORACLE_OUTCOME_UNKNOWN");
            assertThat(observed.await(1, TimeUnit.SECONDS)).isTrue();
            assertProblem(() -> service.open("operator", 1), 409, "ORACLE_RECOVERY_REQUIRED");
            assertThat(requests).hasSize(1);
        } finally {
            release.countDown();
        }
    }

    @Test
    void rejectsOversizedResponses() throws Exception {
        var adapter = start(call -> ok(" ".repeat(65_537)), Duration.ofSeconds(3));
        assertProblem(() -> service(adapter).open("operator", 1), 502, "ORACLE_OUTCOME_UNKNOWN");
    }

    @Test
    void allowsOnlyOneInFlightConfirmationAndSerializesClose() throws Exception {
        var sent = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var adapter = start(call -> {
            if (call == 1) {
                return ok(DIALOG);
            }
            sent.countDown();
            try {
                finish.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return ok(MENU);
        }, Duration.ofSeconds(8));
        var service = service(adapter);
        var id = service.open("operator", 1).session().sessionId();

        try (var worker = Executors.newSingleThreadExecutor()) {
            var first = worker.submit(() -> service.confirmReplacement("operator", id, 1));
            try {
                assertThat(sent.await(3, TimeUnit.SECONDS)).isTrue();
                assertProblem(() -> service.confirmReplacement("operator", id, 1), 409, "ORACLE_REQUEST_IN_PROGRESS");
                assertProblem(() -> service.close("operator", id), 409, "ORACLE_REQUEST_IN_PROGRESS");
                assertProblem(() -> service.confirmReplacement("someone-else", id, 1), 404, "SESSION_NOT_FOUND");
                assertThat(requests).hasSize(2);
            } finally {
                finish.countDown();
            }
            assertThat(first.get(5, TimeUnit.SECONDS).session().status()).isEqualTo("ACTIVE");
        }
    }

    private OracleTestRfSessionAdapter start(IntFunction<Reply> replies, Duration timeout) throws Exception {
        when(location.fromOracle(any(), eq("TEST-LPN"), eq(4))).thenReturn(
            RfSessionAdapter.Screen.putaway(4, testField("location", 100), RfSessionAdapter.PutawayStep.LOCATION,
                List.of(new RfSessionAdapter.Detail("LPN:", "TEST-LPN")), null));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/rf-start", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                requests.add(new WireRequest(exchange.getRequestMethod(), headers.getFirst("Accept"),
                    headers.getFirst("Content-Type"), headers.getFirst("Authorization"),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                Reply reply = replies.apply(requests.size());
                byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(reply.status(), body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        return new OracleTestRfSessionAdapter(json,
            URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/rf-start"),
            timeout, "operator", "test-operator", "test-password", Map.of(
                RfSessionAdapter.PUTAWAY, page -> testLayout(page, "iblpn"),
                RfSessionAdapter.RECEIVING, page -> testLayout(page, "ibdock")), location);
    }

    private Optional<JsonNode> testLayout(JsonNode page, String tag) {
        boolean lpn = "iblpn".equals(tag);
        return tag.equals(page.at(lpn ? "/content/page_content/1/0/tag" : "/content/page_content/0/0/tag").asText())
            ? Optional.of(testField(lpn ? "textLPN" : "dock", 30)) : Optional.empty();
    }

    private JsonNode testField(String field, int limit) {
        var page = json.createObjectNode().put("type", "Page");
        page.putArray("children").addObject().putArray("children").addObject().putObject("properties")
            .put("id", field).put("_maxLength", limit).put("_readOnly", false).put("_alterCase", "Uppercase");
        return page;
    }

    private Reply putawayReply(int call) {
        return ok(switch (call) {
            case 1 -> MENU;
            case 2 -> INBOUND_MENU;
            case 4 -> LOCATION_PAGE;
            default -> LPN_PAGE;
        });
    }

    private RfSessionService service(RfSessionAdapter adapter) {
        return new RfSessionService(adapter, new InMemoryRfSessionStore(256, 4), Clock.systemUTC(),
            Duration.ofMinutes(15), guard);
    }

    private static Reply ok(String body) {
        return new Reply(HttpStatus.OK.value(), body);
    }

    private static void assertProblem(Runnable action, int status, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(RfSessionProblem.class, problem -> {
            assertThat(problem.body().getStatus()).isEqualTo(status);
            assertThat(problem.body().getProperties()).containsEntry("code", code);
            assertThat(problem.getMessage()).doesNotContain("upstream diagnostics", "test-password");
        });
    }

    private record WireRequest(String method, String accept, String contentType, String authorization, String body) {}

    private record Reply(int status, String body) {}

}
