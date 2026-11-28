package com.wms.platform.rf;

import static org.springframework.http.HttpStatus.BAD_GATEWAY;
import static org.springframework.http.HttpStatus.GATEWAY_TIMEOUT;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

final class OracleTestRfSessionAdapter implements RfSessionAdapter {
    private static final URI TEST3_ENDPOINT = URI.create(
        "https://te4.wms.ocs.oraclecloud.com/simfoods_test3/wms/lgfapi/v10/htmlrf/get_next_rwmobile_page");
    private static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final String ROOT_MENU = "Oracle RF menu";
    private static final String REPLACE_SESSION =
        "Another active session exists for same username. That session will end. Proceed?";

    private final ObjectMapper json;
    private final HttpClient client;
    private final URI endpoint;
    private final String applicationUser;
    private final String basicAuthorization;
    private final Duration timeout;
    private final Map<String, Function<JsonNode, Optional<JsonNode>>> layouts;
    private final PutawayLocationScreen location;

    static OracleTestRfSessionAdapter forTest3(ObjectMapper json, String applicationUser, String username,
                                               String password, Map<String, Function<JsonNode, Optional<JsonNode>>> layouts,
                                               PutawayLocationScreen location) {
        return new OracleTestRfSessionAdapter(json, TEST3_ENDPOINT, Duration.ofSeconds(12),
            applicationUser, username, password, layouts, location);
    }

    OracleTestRfSessionAdapter(ObjectMapper json, URI endpoint, Duration timeout, String applicationUser,
                               String username, String password, Map<String, Function<JsonNode, Optional<JsonNode>>> layouts,
                               PutawayLocationScreen location) {
        if (applicationUser.isBlank() || username.isBlank() || username.contains(":") || password.isBlank()) {
            throw new IllegalArgumentException("Invalid Oracle TEST session configuration.");
        }
        this.json = json;
        this.endpoint = endpoint;
        this.timeout = timeout;
        this.layouts = Map.copyOf(layouts);
        this.location = location;
        this.applicationUser = applicationUser;
        this.basicAuthorization = "Basic " + HttpHeaders.encodeBasicAuth(username, password, StandardCharsets.UTF_8);
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public Mode mode() {
        return Mode.ORACLE_TEST;
    }

    @Override
    public boolean supports(long connectionId, String authenticatedUser) {
        return connectionId == 1 && applicationUser.equals(authenticatedUser);
    }

    @Override
    public StartedSession initialize(long connectionId, String authenticatedUser) {
        return post("{}", 1, ROOT_MENU);
    }

    @Override
    public StartedSession selectMenuItem(StartedSession session, int choice) {
        var current = session.screen();
        var menu = session.menuContext();
        String destination = current.menuItems().get(choice - 1).label();
        String body = keyboardInput(session, menu.optionIndexes().get(choice - 1), menu.focusedTag());
        var next = post(body, current.screenRevision() + 1, destination);
        if (INBOUND.equals(destination) && current.menuItems().stream().map(MenuItem::label).toList()
            .equals(next.screen().menuItems().stream().map(MenuItem::label).toList())) {
            throw unknown(BAD_GATEWAY);
        }
        return next;
    }

    @Override
    public StartedSession submitPutawayEntry(StartedSession session, String value) {
        var step = session.screen().putawayStep();
        int revision = session.screen().screenRevision() + 1;
        String body = keyboardInput(session, value, step.tag());
        return switch (step) {
            case LPN -> post(body, page -> page.show(location.fromOracle(page.payload(), value, revision)));
            case LOCATION -> post(body, page -> parseState(page, revision, PUTAWAY,
                "Oracle returned to LPN entry. Verify the destination in Oracle."));
        };
    }

    private String keyboardInput(StartedSession session, String value, String tag) {
        return json.createObjectNode().put("htmlrfid", session.providerHandle()).put("keyboard_input", value)
            .put("action_keys", "").put("focus_tag", tag).toString();
    }

    @Override
    public StartedSession confirmReplacement(StartedSession session) {
        Dialog prompt = session.screen().dialog();
        if (prompt == null || !prompt.canRespond() || !REPLACE_SESSION.equals(prompt.message())) {
            throw new RfSessionProblem(HttpStatus.CONFLICT, "ORACLE_CONFIRMATION_UNAVAILABLE",
                "The current Oracle screen does not allow session replacement confirmation.");
        }
        String body = json.createObjectNode().put("htmlrfid", session.providerHandle())
            .put("keyboard_input", "").put("action_keys", "A").put("focus_tag", "").toString();
        StartedSession confirmed = post(body, session.screen().screenRevision() + 1, ROOT_MENU);
        if (confirmed.menuContext() == null) {
            throw unknown(BAD_GATEWAY);
        }
        return confirmed;
    }

    private StartedSession post(String body, int revision, String destination) {
        return post(body, page -> parseState(page, revision, destination, null));
    }

    private StartedSession post(String body, Function<OraclePage, StartedSession> readPage) {
        HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(timeout)
            .header(HttpHeaders.ACCEPT, "application/json")
            .header(HttpHeaders.CONTENT_TYPE, "application/json")
            .header(HttpHeaders.AUTHORIZATION, basicAuthorization)
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<byte[]> response = exchange(request);
        if (response.statusCode() == 401 || response.statusCode() == 403) {
            throw new RfSessionProblem(BAD_GATEWAY, "ORACLE_AUTH_REJECTED", "Oracle TEST rejected the configured login.");
        }
        if (response.statusCode() != 200) {
            throw unknown(BAD_GATEWAY);
        }
        try {
            JsonNode root = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readTree(response.body());
            require(root != null && root.isObject() && root.path("content").isObject());
            String handle = text(root.path("htmlrfid"), 4096);
            JsonNode clientId = root.path("clientid");
            require(clientId.isMissingNode() || (clientId.isIntegralNumber() && clientId.canConvertToLong()));
            return readPage.apply(new OraclePage(handle, clientId.isMissingNode() ? null : clientId.longValue(), root));
        } catch (IOException | IllegalArgumentException | DataAccessException | IllegalStateException invalid) {
            throw unknown(BAD_GATEWAY);
        }
    }

    private HttpResponse<byte[]> exchange(HttpRequest request) {
        var pending = client.sendAsync(request, info -> new LimitedBody());
        try {
            return pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeoutFailure) {
            pending.cancel(true);
            throw unknown(GATEWAY_TIMEOUT);
        } catch (InterruptedException interrupted) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw unknown(BAD_GATEWAY);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof java.net.http.HttpTimeoutException) {
                throw unknown(GATEWAY_TIMEOUT);
            }
            throw unknown(BAD_GATEWAY);
        }
    }

    private StartedSession parseState(OraclePage page, int revision, String destination, String notice) {
        JsonNode root = page.payload();
        JsonNode content = root.path("content");
        String type = root.path("type").asText();
        if (layouts.containsKey(destination)) {
            require("page".equals(type) && destination.equals(content.path("headers").path("page_title").asText()));
            var layout = layouts.get(destination).apply(root).orElseThrow(() -> new RfSessionProblem(BAD_GATEWAY,
                RfSessionProblem.ORACLE_OUTCOME_UNKNOWN,
                "Oracle opened a page without a matching saved configuration. Check the Oracle TEST session."));
            if (PUTAWAY.equals(destination)) {
                var entry = content.at("/page_content/1/0");
                require(entry.path("focus").asBoolean(false) && entry.path("value").asText().isEmpty());
                return page.show(Screen.putaway(revision, layout, PutawayStep.LPN, List.of(), notice));
            }
            return page.show(new Screen("SCREEN", revision, destination, List.of(), null, layout));
        }
        if (ROOT_MENU.equals(destination) && "dialog".equals(type)) {
            return page.show(dialog(content, revision));
        }
        require("mainmenu".equals(type));
        return menu(page.handle(), page.clientId(), content, revision, destination);
    }

    private record OraclePage(String handle, Long clientId, JsonNode payload) {
        StartedSession show(Screen screen) {
            return new StartedSession(handle, clientId, screen, null);
        }
    }

    private StartedSession menu(String handle, Long id, JsonNode content, int revision, String destination) {
        JsonNode rows = content.path("page_content");
        require(rows.isArray());
        var labels = new ArrayList<String>();
        var indexes = new ArrayList<String>();
        String focusedTag = null;
        for (JsonNode row : rows) {
            require(row.isArray());
            for (JsonNode component : row) {
                require(component.isObject());
                String type = component.path("type").asText();
                if ("menu_button".equals(type)) {
                    JsonNode value = component.path("value");
                    String label = text(value.path("name"), 160);
                    String index = text(value.path("index"), 12);
                    require(!label.contains(handle) && index.matches("[0-9]{1,12}") && !indexes.contains(index));
                    indexes.add(index);
                    labels.add(label);
                } else if ("entry".equals(type) && component.path("focus").asBoolean()) {
                    require(focusedTag == null);
                    focusedTag = text(component.path("tag"), 120);
                }
            }
        }
        Set<String> enabledLabels = INBOUND.equals(destination) ? layouts.keySet() : Set.of(INBOUND);
        var items = RfSessionAdapter.menuItems(labels, "main-menu-choice".equals(focusedTag) ? enabledLabels : Set.of());
        return new StartedSession(handle, id, new Screen("MENU", revision, destination, items, null),
            new MenuContext(focusedTag, indexes));
    }

    private static Screen dialog(JsonNode content, int revision) {
        require("yesno".equals(content.path("dialog_type").asText())
            && content.path("required").isBoolean() && content.path("allow_cancel").isBoolean());
        String upstreamMessage = text(content.path("dialog_message"), 1024);
        boolean replacement = REPLACE_SESSION.equals(upstreamMessage);
        String message = replacement
            ? REPLACE_SESSION : "Oracle returned a startup prompt that requires operator review.";
        var prompt = new Dialog("yesno", message, content.path("required").booleanValue(),
            content.path("allow_cancel").booleanValue(), replacement);
        return new Screen("DIALOG", revision, "Oracle RF startup", List.of(), prompt);
    }

    private static String text(JsonNode value, int maxLength) {
        require(value.isTextual() && !value.textValue().isBlank() && value.textValue().length() <= maxLength
            && value.textValue().codePoints().noneMatch(Character::isISOControl));
        return value.textValue();
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw new IllegalArgumentException("Invalid initial Oracle RF response.");
        }
    }

    private static RfSessionProblem unknown(HttpStatus status) {
        return new RfSessionProblem(status, RfSessionProblem.ORACLE_OUTCOME_UNKNOWN,
            "Oracle TEST may have received the request. Check the existing session before retrying.");
    }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> body = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long received;

        @Override
        public CompletionStage<byte[]> getBody() {
            return body.getBody();
        }

        @Override
        public void onSubscribe(Flow.Subscription upstream) {
            subscription = upstream;
            body.onSubscribe(upstream);
        }

        @Override
        public void onNext(List<ByteBuffer> chunk) {
            received += chunk.stream().mapToLong(ByteBuffer::remaining).sum();
            if (received > MAX_RESPONSE_BYTES) {
                subscription.cancel();
                body.onError(new IOException("Oracle RF response exceeded the configured limit."));
                return;
            }
            body.onNext(chunk);
        }

        @Override
        public void onError(Throwable error) {
            body.onError(error);
        }

        @Override
        public void onComplete() {
            body.onComplete();
        }
    }
}
