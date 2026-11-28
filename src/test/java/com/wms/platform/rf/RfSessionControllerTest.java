package com.wms.platform.rf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms.platform.pilot.LpnEntryPilot;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.wms.platform.config.SecurityConfig;

@WebMvcTest(controllers = RfSessionController.class, properties = {
    "wms.rf.mock.enabled=true", "wms.rf.mock.ttl-seconds=60",
    "wms.rf.mock.inbound-items=RMA Receiving,User Directed Putaway,Another Inbound Screen,Inbound Shipment Receiving"
})
@Import({SecurityConfig.class, RfSessionConfiguration.class, RfSessionControllerTest.TimeConfig.class})
@ActiveProfiles("dev")
class RfSessionControllerTest {
    private static final String SESSIONS = "/api/v1/rf/sessions";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private TestClock clock;
    @MockitoBean private LpnEntryPilot pilot;
    @MockitoBean private InboundShipmentReceivingLayout receiving;
    @MockitoBean private PutawayLocationScreen location;
    @MockitoBean private PutawayDispatchGuard guard;

    @Test
    void opensReadsAndClosesOwnedSessionUsingIssuedCsrfToken() throws Exception {
        var csrfResponse = mvc.perform(get("/api/v1/rf/csrf").with(user("operator")))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andReturn();
        var browserSession = (MockHttpSession) csrfResponse.getRequest().getSession(false);
        assertThat(browserSession).isNotNull();
        var token = json.readTree(csrfResponse.getResponse().getContentAsString());

        var opened = mvc.perform(post(SESSIONS).session(browserSession).with(user("operator"))
                .header(token.path("headerName").asText(), token.path("token").asText())
                .contentType(MediaType.APPLICATION_JSON).content("{\"connectionId\":1}"))
            .andExpect(status().isCreated())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.session.mode").value("MOCK"))
            .andExpect(jsonPath("$.session.status").value("ACTIVE"))
            .andExpect(jsonPath("$.screen.menuItems[0].label").value("Inbound"))
            .andReturn().getResponse();
        String path = opened.getHeader("Location");
        assertThat(path).startsWith(SESSIONS + "/");
        assertThat(opened.getContentAsString()).doesNotContain("providerHandle", "htmlrfid", "clientid", "operator");
        mvc.perform(get(path).with(user("operator")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.screenRevision").value(1));
        mvc.perform(get(path + "/screen").with(user("operator")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.responseType").value("MENU"));

        mvc.perform(delete(path).session(browserSession).with(user("operator"))
                .header(token.path("headerName").asText(), token.path("token").asText()))
            .andExpect(status().isNoContent());
        mvc.perform(get(path).with(user("operator"))).andExpect(status().isNotFound());
    }

    @Test
    void doesNotExposeAnotherUsersSession() throws Exception {
        String path = open("owner", 1).andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location");
        mvc.perform(get(path).with(user("other")))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SESSION_NOT_FOUND"));
        mvc.perform(get(path + "/screen").with(user("other"))).andExpect(status().isNotFound());
        mvc.perform(delete(path).with(user("other")).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(get(path).with(user("owner"))).andExpect(status().isOk());
    }

    @Test
    void selectsOnlyCurrentAvailableMenuChoicesAndReturnsTheSavedLayout() throws Exception {
        var layout = json.readTree("{\"type\":\"Page\",\"properties\":{\"title\":\"User Directed Putaway\"}}");
        when(pilot.latestConfiguration()).thenReturn(Optional.of(layout));
        String path = open("navigator", 1).andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location");
        String inbound = "{\"screenRevision\":1,\"choice\":1}";
        String putaway = "{\"screenRevision\":2,\"choice\":2}";

        mvc.perform(post(path + "/menu-choice").with(user("navigator"))
                .contentType(MediaType.APPLICATION_JSON).content(inbound))
            .andExpect(status().isForbidden());
        choose(path, "other", inbound).andExpect(status().isNotFound());
        choose(path, "navigator", inbound).andExpect(status().isOk())
            .andExpect(jsonPath("$.screen.title").value("Inbound"))
            .andExpect(jsonPath("$.screen.menuItems[1].label").value("User Directed Putaway"))
            .andExpect(jsonPath("$.screen.menuItems[1].choice").value(2))
            .andExpect(jsonPath("$.screen.menuItems[3].choice").value(4))
            .andExpect(jsonPath("$.screen.menuItems[2].label").value("Another Inbound Screen"));
        choose(path, "navigator", inbound).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("STALE_SCREEN"));
        choose(path, "navigator", "{\"screenRevision\":2,\"choice\":3}").andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("MENU_CHOICE_UNAVAILABLE"));
        choose(path, "navigator", putaway).andExpect(status().isOk())
            .andExpect(jsonPath("$.screen.screenRevision").value(3))
            .andExpect(jsonPath("$.screen.responseType").value("SCREEN"))
            .andExpect(jsonPath("$.screen.configuration.properties.title").value("User Directed Putaway"));
    }

    @Test
    void rejectsUnauthenticatedRequestsAndWritesWithoutCsrf() throws Exception {
        mvc.perform(get("/api/v1/rf/csrf")).andExpect(status().isUnauthorized());
        mvc.perform(post(SESSIONS).with(user("operator")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"connectionId\":1}"))
            .andExpect(status().isForbidden());
    }

    @Test
    void requiresCsrfAndExplicitYesForReplacementAndKeepsMockSessionsLocal() throws Exception {
        String path = open("confirmation-operator", 1).andExpect(status().isCreated())
            .andReturn().getResponse().getHeader("Location") + "/confirm-replacement";
        mvc.perform(post(path).with(user("confirmation-operator"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"screenRevision\":1,\"decision\":\"YES\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(post(path).with(user("confirmation-operator")).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"screenRevision\":1,\"decision\":\"NO\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("CONFIRMATION_REQUIRED"));
        mvc.perform(post(path).with(user("confirmation-operator")).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"screenRevision\":1,\"decision\":\"YES\"}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ORACLE_CONFIRMATION_UNAVAILABLE"));
    }

    @Test
    void rejectsInvalidRequestsAndUnconfiguredConnections() throws Exception {
        open("operator", 0).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        open("operator", 2).andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("CONNECTION_NOT_FOUND"));
        mvc.perform(get(SESSIONS + "/invalid").with(user("operator")))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void returnsGoneForExpiredOwnedSessionsAndThenPrunesThem() throws Exception {
        String path = open("expiry-owner", 1).andExpect(status().isCreated())
            .andReturn().getResponse().getHeader("Location");
        Instant now = clock.instant();
        clock.set(now.plusSeconds(60));
        try {
            mvc.perform(get(path + "/screen").with(user("expiry-owner")))
                .andExpect(status().isGone()).andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
            mvc.perform(get(path).with(user("other"))).andExpect(status().isNotFound());
            clock.set(now.plusSeconds(120));
            mvc.perform(get(path).with(user("expiry-owner"))).andExpect(status().isNotFound());
        } finally {
            clock.set(now);
        }
    }

    @Test
    void enforcesPerUserCapacityAcrossConcurrentStarts() throws Exception {
        var calls = new ArrayList<Callable<Integer>>();
        for (int index = 0; index < 8; index++) {
            calls.add(() -> open("concurrent-operator", 1).andReturn().getResponse().getStatus());
        }
        try (var executor = Executors.newFixedThreadPool(8)) {
            var results = new ArrayList<Integer>();
            for (var answer : executor.invokeAll(calls)) {
                results.add(answer.get());
            }
            assertThat(results).containsExactlyInAnyOrder(201, 201, 201, 201, 429, 429, 429, 429);
        }
        open("other-operator", 1).andExpect(status().isCreated());
    }

    private ResultActions open(String owner, long connectionId) throws Exception {
        return mvc.perform(post(SESSIONS).with(user(owner)).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content("{\"connectionId\":" + connectionId + "}"));
    }

    private ResultActions choose(String path, String owner, String body) throws Exception {
        return mvc.perform(post(path + "/menu-choice").with(user(owner)).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TimeConfig {
        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock();
        }
    }

    static final class TestClock extends Clock {
        private volatile Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void set(Instant instant) {
            now = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
