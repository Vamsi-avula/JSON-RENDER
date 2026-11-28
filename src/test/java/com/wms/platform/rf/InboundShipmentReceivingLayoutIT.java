package com.wms.platform.rf;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest
@ActiveProfiles({"test", "dev"})
class InboundShipmentReceivingLayoutIT {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17.6-alpine");

    @Autowired private InboundShipmentReceivingLayout receiving;
    @Autowired private ObjectMapper json;

    @Test
    void matchesTheCapturedEntryPageToTheSeededFlexiLayout() throws Exception {
        var response = json.readTree("""
            {"type":"page","content":{"headers":{"page_title":"Inbound Shipment Receiving"},"page_content":[
              [{"type":"entry","tag":"ibdock","sub_type":"","label":"Dock: ","max_length":20,
                "force_caps":true,"required":false,"readonly":false,"focus":true}],
              [{"type":"entry","tag":"ibshipment","sub_type":"barcode","label":"Shipment: ","max_length":30,
                "force_caps":true,"required":false,"readonly":false}],
              [{"type":"entry","tag":"ibtrailer","sub_type":"barcode","label":"Trailer: ","max_length":30,
                "force_caps":true,"required":false,"readonly":false}],
              [{"type":"entry","tag":"ibshipmenttype","sub_type":"","label":"Shpmt Type: ","max_length":20,
                "force_caps":false,"required":false,"readonly":true}],
              [{"type":"entry","tag":"iblpn","sub_type":"barcode","label":"LPN: ","max_length":30,
                "force_caps":true,"required":true,"readonly":false}]
            ]}}
            """);
        var layout = receiving.matchingConfiguration(response).orElseThrow();
        assertThat(layout.at("/properties/id").asText()).isEqualTo("INBOUND_SHIPMENT_RECEIVING_ENTRY");
        try (var input = new ClassPathResource("schemas/flexi-page.schema.json").getInputStream()) {
            var schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema(json.readTree(input));
            assertThat(schema.validate(layout)).isEmpty();
        }
        var shipmentType = (ObjectNode) response.at("/content/page_content/3/0");
        shipmentType.put("readonly", false);
        assertThat(receiving.matchingConfiguration(response)).isEmpty();
    }
}
