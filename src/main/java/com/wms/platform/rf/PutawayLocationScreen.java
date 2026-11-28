package com.wms.platform.rf;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
@Profile("dev & !prod")
class PutawayLocationScreen {
    private static final List<String> LABELS = List.of("LPN:", "Pref Area:", "Pref Aisle:", "Curr locn:",
        "PA Type:", "Putaway description:");

    private final JdbcClient db;
    private final ObjectMapper json;

    PutawayLocationScreen(JdbcClient db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    RfSessionAdapter.Screen fromOracle(JsonNode page, String lpn, int revision) {
        var content = page.path("content");
        var rows = content.path("page_content");
        require("page".equals(page.path("type").asText())
            && RfSessionAdapter.PUTAWAY.equals(content.path("headers").path("page_title").asText())
            && rows.isArray() && rows.size() == LABELS.size() + 1);

        var details = new ArrayList<RfSessionAdapter.Detail>();
        for (int i = 0; i < LABELS.size(); i++) {
            var row = rows.path(i);
            String label = LABELS.get(i);
            require(row.isArray() && (row.size() == 1 || row.size() == 2) && label.equals(labelValue(row.path(0))));
            String value = row.size() == 2 ? labelValue(row.path(1)) : "";
            details.add(new RfSessionAdapter.Detail(label, value));
        }
        require(lpn.equals(details.getFirst().value()));

        var entryRow = rows.path(LABELS.size());
        var entry = entryRow.path(0);
        require(entryRow.isArray() && entryRow.size() == 1
            && "entry".equals(entry.path("type").asText()) && "Locn:".equals(entry.path("label").asText().strip())
            && RfSessionAdapter.PutawayStep.LOCATION.tag().equals(entry.path("tag").asText())
            && "barcode".equals(entry.path("sub_type").asText())
            && entry.path("barcode_types").isArray() && entry.path("barcode_types").size() == 1
            && "Location".equals(entry.path("barcode_types").path(0).asText())
            && entry.path("max_length").isIntegralNumber() && entry.path("max_length").canConvertToInt()
            && entry.path("max_length").intValue() == 100
            && entry.path("required").isBoolean() && entry.path("required").asBoolean()
            && entry.path("focus").isBoolean() && entry.path("focus").asBoolean()
            && entry.path("readonly").isBoolean() && !entry.path("readonly").asBoolean()
            && entry.path("force_caps").isBoolean() && entry.path("force_caps").asBoolean()
            && entry.path("value").isTextual() && entry.path("value").textValue().isEmpty());
        return location(revision, details);
    }

    RfSessionAdapter.Screen mock(String lpn, String currentLocation, int revision) {
        return location(revision, List.of(new RfSessionAdapter.Detail("LPN:", lpn),
            new RfSessionAdapter.Detail("Curr locn:", currentLocation)));
    }

    private RfSessionAdapter.Screen location(int revision, List<RfSessionAdapter.Detail> details) {
        String stored = db.sql("SELECT configuration FROM rf_screen_configuration WHERE screen_id = :id")
            .param("id", "USER_DIRECTED_PUTAWAY_LOCATION_ENTRY").query(String.class).single();
        try {
            return RfSessionAdapter.Screen.putaway(revision, json.readTree(stored),
                RfSessionAdapter.PutawayStep.LOCATION, details, null);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Stored putaway location configuration is unreadable.", invalid);
        }
    }

    private static String labelValue(JsonNode label) {
        var value = label.path("value");
        require("label".equals(label.path("type").asText()) && value.isTextual()
            && value.textValue().length() <= 256 && value.textValue().codePoints().noneMatch(Character::isISOControl));
        return value.textValue().strip();
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw new IllegalArgumentException("The Oracle response does not match the putaway location screen.");
        }
    }
}
