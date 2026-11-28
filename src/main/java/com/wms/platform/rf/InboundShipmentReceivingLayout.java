package com.wms.platform.rf;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
@Profile("dev & !prod")
class InboundShipmentReceivingLayout {
    private static final String SCREEN_ID = "INBOUND_SHIPMENT_RECEIVING_ENTRY";
    private static final List<String> ENTRY_TAGS = List.of("ibdock", "ibshipment", "ibtrailer", "ibshipmenttype", "iblpn");

    private final JdbcClient db;
    private final ObjectMapper json;

    InboundShipmentReceivingLayout(JdbcClient db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    Optional<JsonNode> configuration() {
        return db.sql("SELECT configuration FROM rf_screen_configuration WHERE screen_id = :id")
            .param("id", SCREEN_ID).query(String.class).optional().map(this::parse);
    }

    Optional<JsonNode> matchingConfiguration(JsonNode page) {
        var content = page.path("content");
        if (!"page".equals(page.path("type").asText())
            || !RfSessionAdapter.RECEIVING.equals(content.path("headers").path("page_title").asText())) {
            return Optional.empty();
        }
        return configuration().filter(layout -> matchesEntries(content.path("page_content"), layout));
    }

    private static boolean matchesEntries(JsonNode rows, JsonNode layout) {
        var fields = layout.at("/children/0/children");
        if (!rows.isArray() || rows.size() != ENTRY_TAGS.size() || fields.size() != ENTRY_TAGS.size()) {
            return false;
        }
        for (int i = 0; i < ENTRY_TAGS.size(); i++) {
            var row = rows.path(i);
            var field = fields.path(i).path("properties");
            if (!row.isArray() || row.size() != 1 || !matchesEntry(row.path(0), ENTRY_TAGS.get(i), field)) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesEntry(JsonNode entry, String tag, JsonNode field) {
        return "entry".equals(entry.path("type").asText())
            && tag.equals(entry.path("tag").asText())
            && entry.path("label").asText().strip().equals(field.path("label").asText())
            && entry.path("max_length").equals(field.path("_maxLength"))
            && entry.path("readonly").equals(field.path("_readOnly"))
            && entry.path("required").equals(field.path("_required"))
            && entry.path("force_caps").isBoolean()
            && (entry.path("force_caps").asBoolean() ? "Uppercase" : "None").equals(field.path("_alterCase").asText())
            && (field.path("_barcode").asBoolean() ? "barcode" : "").equals(entry.path("sub_type").asText());
    }

    private JsonNode parse(String layout) {
        try {
            return json.readTree(layout);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Stored receiving configuration is unreadable.", invalid);
        }
    }
}
