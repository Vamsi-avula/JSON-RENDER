package com.wms.platform.rf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest
@ActiveProfiles({"test", "dev"})
class PutawayLocationScreenIT {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17.6-alpine");

    @Autowired private PutawayLocationScreen location;
    @Autowired private PutawayDispatchGuard guard;
    @Autowired private JdbcClient db;
    @Autowired private ObjectMapper json;

    @Test
    void showsOracleDetailsAndRejectsALocationScreenForTheWrongLpn() throws Exception {
        var payload = json.readTree("""
            {"type":"page","content":{"headers":{"page_title":"User Directed Putaway"},"page_content":[
              [{"type":"label","value":"LPN:"},{"type":"label","value":"TEST-LPN"}],
              [{"type":"label","value":"Pref Area:"},{"type":"label","value":"0"}],
              [{"type":"label","value":"Pref Aisle:"}],
              [{"type":"label","value":"Curr locn:"},{"type":"label","value":"TEST-STAGING"}],
              [{"type":"label","value":"PA Type:"},{"type":"label","value":"TEST"}],
              [{"type":"label","value":"Putaway description:"},{"type":"label","value":"Test layout"}],
              [{"type":"entry","label":"Locn: ","sub_type":"barcode","tag":"locn-barcode","value":"",
                "barcode_types":["Location"],"max_length":100,"required":true,"focus":true,
                "readonly":false,"force_caps":true}]
            ]}}
            """);
        var screen = location.fromOracle(payload, "TEST-LPN", 4);
        assertThat(screen.putawayStep()).isEqualTo(RfSessionAdapter.PutawayStep.LOCATION);
        assertThat(screen.details()).contains(new RfSessionAdapter.Detail("Pref Aisle:", ""),
            new RfSessionAdapter.Detail("Curr locn:", "TEST-STAGING"));
        assertThat(screen.configuration().at("/children/0/children/0/properties/id").asText()).isEqualTo("location");
        assertThatThrownBy(() -> location.fromOracle(payload, "DIFFERENT-LPN", 4))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reservationSurvivesANewGuardAndOnlyItsOwnerReleasesIt() {
        var session = UUID.randomUUID();
        guard.reserve(1L, session, 4);
        try {
            var restarted = new PutawayDispatchGuard(db);
            assertThat(restarted.pending()).isTrue();
            assertThatThrownBy(() -> restarted.reserve(1L, UUID.randomUUID(), 4)).isInstanceOf(RfSessionProblem.class);
            restarted.release(1L, UUID.randomUUID(), 4);
            assertThat(restarted.pending()).isTrue();
        } finally {
            guard.release(1L, session, 4);
        }
        assertThat(guard.pending()).isFalse();
    }
}
