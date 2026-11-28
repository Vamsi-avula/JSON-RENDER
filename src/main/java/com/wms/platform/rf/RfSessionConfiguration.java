package com.wms.platform.rf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms.platform.pilot.LpnEntryPilot;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;

@Configuration(proxyBeanMethods = false)
@Profile("dev & !prod")
@ConditionalOnExpression("${wms.rf.mock.enabled:false} || ${wms.rf.oracle-test.enabled:false}")
class RfSessionConfiguration {
    private static final String PUTAWAY = RfSessionAdapter.PUTAWAY;
    private static final String RECEIVING = RfSessionAdapter.RECEIVING;
    private static final String DEFAULT_INBOUND_ITEMS = "Inbound Shipment Receiving,RMA Receiving,Plant Directed Putaway,"
        + "System Directed Putaway,User Directed Putaway,Receiving w/ Putaway,Update Pallet Type,Label Putaway,"
        + "Receive X-Dock Shipment";

    @Bean
    RfSessionAdapter rfSessionAdapter(ObjectMapper json, Environment environment,
                                      LpnEntryPilot pilot, InboundShipmentReceivingLayout receiving,
                                      PutawayLocationScreen location,
                                      @Value("${wms.rf.mock.enabled:false}") boolean mock,
                                      @Value("${wms.rf.oracle-test.enabled:false}") boolean oracleTest,
                                      @Value("${wms.rf.mock.inbound-items:" + DEFAULT_INBOUND_ITEMS + "}")
                                      List<String> inboundItems) {
        if (mock == oracleTest) {
            throw new IllegalStateException("Enable exactly one RF session mode.");
        }
        if (mock) {
            return new MockRfSessionAdapter(inboundItems.stream().map(String::strip)
                .filter(label -> !label.isEmpty()).toList(),
                Map.of(PUTAWAY, pilot::latestConfiguration, RECEIVING, receiving::configuration),
                location, new LinkedHashMap<>());
        }
        return OracleTestRfSessionAdapter.forTest3(json,
            environment.getRequiredProperty("wms.rf.oracle-test.application-user"),
            environment.getRequiredProperty("wms.rf.oracle-test.username"),
            environment.getRequiredProperty("wms.rf.oracle-test.password"),
            Map.of(PUTAWAY, pilot::matchingConfiguration, RECEIVING, receiving::matchingConfiguration), location);
    }

    @Bean
    RfSessionStore rfSessionStore() {
        return new InMemoryRfSessionStore(256, 4);
    }

    @Bean
    Clock rfClock() {
        return Clock.systemUTC();
    }

    @Bean
    RfSessionService rfSessionService(RfSessionAdapter adapter, RfSessionStore store, Clock clock, PutawayDispatchGuard guard,
                                     @Value("${wms.rf.mock.ttl-seconds:900}") long mockTtlSeconds,
                                     @Value("${wms.rf.oracle-test.ttl-seconds:900}") long oracleTtlSeconds) {
        long ttlSeconds = adapter.mode() == RfSessionAdapter.Mode.MOCK ? mockTtlSeconds : oracleTtlSeconds;
        return new RfSessionService(adapter, store, clock, Duration.ofSeconds(ttlSeconds), guard);
    }

    private record MockRfSessionAdapter(List<String> inboundItems,
                                        Map<String, Supplier<Optional<JsonNode>>> layouts, PutawayLocationScreen location,
                                        LinkedHashMap<String, String> locations) implements RfSessionAdapter {
        @Override
        public Mode mode() {
            return Mode.MOCK;
        }

        @Override
        public boolean supports(long connectionId, String authenticatedUser) {
            return connectionId == 1;
        }

        @Override
        public StartedSession initialize(long connectionId, String authenticatedUser) {
            return new StartedSession(UUID.randomUUID().toString(), null,
                new Screen("MENU", 1, "Mock RF menu", RfSessionAdapter.menuItems(List.of(INBOUND), Set.of(INBOUND)), null), null);
        }

        @Override
        public StartedSession selectMenuItem(StartedSession session, int choice) {
            int revision = session.screen().screenRevision() + 1;
            String label = session.screen().menuItems().get(choice - 1).label();
            Screen next = INBOUND.equals(label)
                ? new Screen("MENU", revision, INBOUND, RfSessionAdapter.menuItems(inboundItems, layouts.keySet()), null)
                : screen(label, revision, null);
            return new StartedSession(session.providerHandle(), null, next, null);
        }

        @Override
        public StartedSession submitPutawayEntry(StartedSession session, String value) {
            int revision = session.screen().screenRevision() + 1;
            Screen next;
            if (session.screen().putawayStep() == PutawayStep.LPN) {
                next = location.mock(value, locations.getOrDefault(value, "TEST-STAGING"), revision);
            } else {
                next = screen(PUTAWAY, revision, "Mock move recorded.");
                locations.put(session.screen().details().getFirst().value(), value);
                if (locations.size() > 256) {
                    locations.pollFirstEntry();
                }
            }
            return new StartedSession(session.providerHandle(), null, next, null);
        }

        private Screen screen(String label, int revision, String notice) {
            var layout = layouts.get(label).get().orElseThrow(() ->
                new RfSessionProblem(HttpStatus.CONFLICT, "SCREEN_CONFIGURATION_NOT_FOUND",
                    "Load the saved screen configuration before opening this menu choice."));
            return PUTAWAY.equals(label) ? Screen.putaway(revision, layout, PutawayStep.LPN, List.of(), notice)
                : new Screen("SCREEN", revision, label, List.of(), null, layout);
        }
    }
}
