package com.wms.platform.pilot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"test", "dev"})
class LpnEntryPilotIT {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17.6-alpine");

    @Autowired private LpnEntryPilot pilot;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcClient db;
    @Autowired private MockMvc mvc;

    @Test
    @WithMockUser
    void storesSanitizedCaptureAndRetrievesOneVersionAfterReimport() throws Exception {
        var capture = (ObjectNode) json.readTree("""
            {
              "type": "page", "htmlrfid": "synthetic-session", "clientid": 123,
              "content": {
                "headers": {"page_title": "User Directed Putaway", "fac_code": "synthetic-facility"},
                "page_content": [
                  [{"type":"label", "value":"LPN: "}],
                  [{"type":"entry", "tag":"iblpn", "sub_type":"barcode", "value":"synthetic-lpn",
                    "focus":true, "required":true, "readonly":false, "force_caps":true,
                    "max_length":30, "barcode_types":["IB Container","Pallet"]}]
                ]
              }
            }
            """);
        var saved = pilot.importCapture(capture);
        var entry = (ObjectNode) capture.at("/content/page_content/1/0");
        entry.put("value", "another-lpn").put("focus", false);
        capture.put("htmlrfid", "another-session");
        assertThat(pilot.importCapture(capture)).isEqualTo(saved);
        assertThat(pilot.matchingConfiguration(capture)).contains(saved.configuration());
        assertThat(db.sql("SELECT count(*) FROM lpn_pilot_configuration").query(Long.class).single())
            .isEqualTo(1L);
        assertThat(db.sql("SELECT count(*) FROM lpn_pilot_capture").query(Long.class).single()).isEqualTo(1L);
        var sanitized = json.readTree(db.sql("SELECT payload FROM lpn_pilot_capture WHERE id = :id")
            .param("id", saved.captureId()).query(String.class).single());
        assertThat(sanitized.toString()).doesNotContain("synthetic", "htmlrfid", "clientid", "focus", "fac_code");
        assertThat(sanitized.at("/content/page_content/1/0/tag").asText()).isEqualTo("iblpn");

        mvc.perform(get("/api/v1/pilot/lpn-entry/versions/{id}", saved.versionId()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.configuration.properties.id").value("USER_DIRECTED_PUTAWAY_LPN_ENTRY"))
            .andExpect(jsonPath("$.configuration.children[0].children[0].properties._maxLength").value(30));
        mvc.perform(get("/api/v1/pilot/lpn-entry/versions/{id}", Long.MAX_VALUE))
            .andExpect(status().isNotFound());

        entry.put("max_length", 31);
        assertThat(pilot.matchingConfiguration(capture)).isEmpty();
        assertThat(pilot.importCapture(capture).versionId()).isNotEqualTo(saved.versionId());
        assertThat(pilot.latestConfiguration()).contains(pilot.matchingConfiguration(capture).orElseThrow());

        entry.put("tag", "locn-barcode");
        assertThatThrownBy(() -> pilot.importCapture(capture)).isInstanceOf(IllegalArgumentException.class);
        assertThat(db.sql("SELECT count(*) FROM lpn_pilot_configuration").query(Long.class).single())
            .isEqualTo(2L);
        assertThat(db.sql("SELECT count(*) FROM lpn_pilot_capture").query(Long.class).single()).isEqualTo(2L);
    }
}
