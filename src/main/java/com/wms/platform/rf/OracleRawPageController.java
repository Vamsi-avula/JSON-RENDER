package com.wms.platform.rf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("dev & !prod")
@ConditionalOnProperty(name = "wms.rf.raw.enabled", havingValue = "true")
@RequestMapping("/api/v1/oracle/rf")
class OracleRawPageController {
    private static final URI ENDPOINT = URI.create(
        "https://te4.wms.ocs.oraclecloud.com/simfoods_test3//wms/lgfapi/v10/htmlrf/get_next_rwmobile_page");
    private final ObjectMapper json;
    private final String applicationUser;
    private final HttpRequest request;
    private final Duration timeout;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER).build();

    @org.springframework.beans.factory.annotation.Autowired
    OracleRawPageController(ObjectMapper json,
        @Value("${wms.rf.raw.application-user}") String applicationUser,
        @Value("${wms.rf.raw.username}") String username,
        @Value("${wms.rf.raw.password}") String password,
        @Value("${wms.rf.raw.route-cookie:}") String routeCookie) {
        this(json, applicationUser, username, password, routeCookie, ENDPOINT, Duration.ofSeconds(12));
    }

    OracleRawPageController(ObjectMapper json, String applicationUser, String username, String password,
                            String routeCookie, URI endpoint, Duration timeout) {
        if (applicationUser.isBlank() || username.isBlank() || username.contains(":") || password.isBlank()
            || !routeCookie.matches("[a-zA-Z0-9_-]*")) {
            throw new IllegalArgumentException("Invalid Oracle raw page configuration.");
        }
        this.json = json;
        this.applicationUser = applicationUser;
        this.timeout = timeout;
        var builder = HttpRequest.newBuilder(endpoint).timeout(timeout)
            .header(HttpHeaders.CONTENT_TYPE, "application/json")
            .header(HttpHeaders.ACCEPT, "application/json")
            .header(HttpHeaders.AUTHORIZATION, "Basic " + HttpHeaders.encodeBasicAuth(username, password, StandardCharsets.UTF_8))
            .POST(HttpRequest.BodyPublishers.ofString("{}"));
        if (!routeCookie.isBlank()) {
            builder.header(HttpHeaders.COOKIE, "X-Oracle-HTMLRF-LBS-Route=" + routeCookie);
        }
        request = builder.build();
    }

    @GetMapping("/csrf")
    ResponseEntity<RfSessionController.CsrfView> csrf(CsrfToken token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(new RfSessionController.CsrfView(token.getHeaderName(), token.getToken()));
    }

    @PostMapping(value = "/get-next-rwmobile-page", consumes = "application/json", produces = "application/json")
    ResponseEntity<JsonNode> nextPage(Principal principal, @RequestBody JsonNode body) {
        if (!applicationUser.equals(principal.getName())) {
            throw new RfSessionProblem(HttpStatus.FORBIDDEN, "ORACLE_ACCESS_DENIED", "This application user cannot access Oracle.");
        }
        if (!body.isObject() || !body.isEmpty()) {
            throw new RfSessionProblem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Send an empty JSON object: {}.");
        }
        var pending = client.sendAsync(request, info -> new OracleTestRfSessionAdapter.LimitedBody());
        try {
            var response = pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (response.statusCode() == 401 || response.statusCode() == 403) {
                throw new RfSessionProblem(HttpStatus.BAD_GATEWAY, "ORACLE_AUTH_REJECTED", "Oracle rejected the configured login.");
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw failure(HttpStatus.BAD_GATEWAY);
            }
            JsonNode page = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(response.body());
            if (page == null || !page.isObject()) {
                throw failure(HttpStatus.BAD_GATEWAY);
            }
            return ResponseEntity.status(response.statusCode()).cacheControl(CacheControl.noStore()).body(page);
        } catch (TimeoutException failure) {
            pending.cancel(true);
            throw failure(HttpStatus.GATEWAY_TIMEOUT);
        } catch (InterruptedException failure) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw failure(HttpStatus.BAD_GATEWAY);
        } catch (ExecutionException failure) {
            throw failure(failure.getCause() instanceof java.net.http.HttpTimeoutException
                ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.BAD_GATEWAY);
        } catch (java.io.IOException failure) {
            throw failure(HttpStatus.BAD_GATEWAY);
        }
    }

    private static RfSessionProblem failure(HttpStatus status) {
        return new RfSessionProblem(status, "ORACLE_OUTCOME_UNKNOWN",
            "Oracle may have received the request. Check the Oracle session before retrying.");
    }

    @ExceptionHandler(RfSessionProblem.class)
    ResponseEntity<ProblemDetail> problem(RfSessionProblem exception) {
        return ResponseEntity.status(exception.body().getStatus()).cacheControl(CacheControl.noStore()).body(exception.body());
    }
}
