package com.wms.platform.rf;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class OracleRawPageControllerTest {
    private final ObjectMapper json = new ObjectMapper();
    private HttpServer server;
    private final AtomicInteger calls = new AtomicInteger();
    private String authorization;
    private String cookie;
    private String body;
    private String method;
    private String contentType;

    @AfterEach
    void stop() { if (server != null) server.stop(0); }

    @Test
    void sendsBasicCredentialsCookieAndEmptyObjectAndReturnsUnmodifiedJson() throws Exception {
        var controller = start(200, "{\"htmlrfid\":\"test-handle\",\"content\":{\"custom\":true}}");
        var response = controller.nextPage(() -> "operator", json.createObjectNode());
        assertThat(response.getBody()).isEqualTo(json.readTree("{\"htmlrfid\":\"test-handle\",\"content\":{\"custom\":true}}"));
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(authorization).isEqualTo("Basic dGVzdC11c2VyOnRlc3QtcGFzc3dvcmQ=");
        assertThat(cookie).isEqualTo("X-Oracle-HTMLRF-LBS-Route=route123");
        assertThat(body).isEqualTo("{}");
        assertThat(method).isEqualTo("POST");
        assertThat(contentType).isEqualTo("application/json");
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void rejectsOtherUsersAndNonemptyBodiesBeforeDispatch() throws Exception {
        var controller = start(200, "{}");
        assertThatThrownBy(() -> controller.nextPage(() -> "other", json.createObjectNode()))
            .isInstanceOfSatisfying(RfSessionProblem.class, e -> assertThat(e.body().getStatus()).isEqualTo(403));
        assertThatThrownBy(() -> controller.nextPage(() -> "operator", json.createObjectNode().put("action_keys", "A")))
            .isInstanceOfSatisfying(RfSessionProblem.class, e -> assertThat(e.body().getStatus()).isEqualTo(400));
        assertThat(calls.get()).isZero();
    }

    @Test
    void sanitizesOracleAuthenticationErrorsWithoutRetry() throws Exception {
        var controller = start(401, "private diagnostic");
        assertThatThrownBy(() -> controller.nextPage(() -> "operator", json.createObjectNode()))
            .isInstanceOfSatisfying(RfSessionProblem.class, e -> {
                assertThat(e.body().getStatus()).isEqualTo(502);
                assertThat(e.body().getProperties()).containsEntry("code", "ORACLE_AUTH_REJECTED");
                assertThat(e.getMessage()).doesNotContain("private diagnostic", "test-password");
            });
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void rejectsInvalidJson() throws Exception {
        var controller = start(200, "<html>login</html>");
        assertThatThrownBy(() -> controller.nextPage(() -> "operator", json.createObjectNode()))
            .isInstanceOfSatisfying(RfSessionProblem.class, e -> assertThat(e.body().getStatus()).isEqualTo(502));
    }

    private OracleRawPageController start(int status, String response) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/rf", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                authorization = exchange.getRequestHeaders().getFirst("Authorization");
                cookie = exchange.getRequestHeaders().getFirst("Cookie");
                contentType = exchange.getRequestHeaders().getFirst("Content-Type");
                method = exchange.getRequestMethod();
                body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        return new OracleRawPageController(json, "operator", "test-user", "test-password", "route123",
            URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/rf"), Duration.ofSeconds(2));
    }
}
