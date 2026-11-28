package com.wms.platform.pilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

@Component
class LpnEntryMapper {
    private static final String TITLE = "User Directed Putaway";
    private static final String TAG = "iblpn";
    static final String SCREEN_ID = "USER_DIRECTED_PUTAWAY_LPN_ENTRY";

    private final ObjectMapper json;

    LpnEntryMapper(ObjectMapper json) {
        this.json = json;
    }

    Mapping map(JsonNode source) {
        require(source != null && source.isObject());
        JsonNode content = source.path("content");
        JsonNode rows = content.path("page_content");
        require(source.path("type").asText().equals("page")
            && content.path("headers").path("page_title").asText().equals(TITLE)
            && rows.isArray() && rows.size() == 2
            && isSingleCell(rows.path(0)) && isSingleCell(rows.path(1)));
        JsonNode label = rows.path(0).path(0);
        JsonNode entry = rows.path(1).path(0);
        JsonNode length = entry.path("max_length");
        JsonNode barcodeTypes = entry.path("barcode_types");
        require(label.path("type").asText().equals("label") && label.path("value").asText().strip().equals("LPN:")
            && entry.path("type").asText().equals("entry") && entry.path("tag").asText().equals(TAG)
            && entry.path("sub_type").asText().equals("barcode")
            && entry.path("required").isBoolean() && entry.path("readonly").isBoolean()
            && entry.path("force_caps").isBoolean() && length.isIntegralNumber()
            && length.canConvertToInt() && length.intValue() > 0
            && barcodeTypes.isArray() && barcodeTypes.size() == 2
            && barcodeTypes.path(0).asText().equals("IB Container")
            && barcodeTypes.path(1).asText().equals("Pallet"));

        ObjectNode capture = json.createObjectNode().put("type", "page");
        ObjectNode sanitizedContent = capture.putObject("content");
        sanitizedContent.putObject("headers").put("page_title", TITLE);
        var controls = sanitizedContent.putArray("ctrl_keys");
        for (JsonNode control : content.path("ctrl_keys")) {
            String key = control.path("key").asText();
            String caption = control.path("value").asText();
            if (("X".equals(key) && "Ctrl-X: Exit App".equals(caption))
                || ("W".equals(key) && "Ctrl-W: Previous screen".equals(caption))) {
                controls.addObject().put("key", key).put("value", caption);
            }
        }
        var sanitizedRows = sanitizedContent.putArray("page_content");
        sanitizedRows.addArray().addObject().put("type", "label").put("value", "LPN:");
        sanitizedRows.addArray().addObject().put("type", "entry").put("tag", TAG)
            .put("sub_type", "barcode").put("required", entry.path("required").booleanValue())
            .put("readonly", entry.path("readonly").booleanValue())
            .put("force_caps", entry.path("force_caps").booleanValue())
            .put("max_length", length.intValue()).set("barcode_types", barcodeTypes.deepCopy());

        ObjectNode configuration = json.createObjectNode().put("type", "Page");
        configuration.putObject("properties").put("id", SCREEN_ID).put("title", TITLE);
        configuration.putArray("children").addObject().put("type", "Content").put("zone", "content")
            .putArray("children").addObject().put("type", "TextInput")
            .putObject("properties").put("id", "textLPN").put("label", "LPN:")
            .put("_required", entry.path("required").booleanValue())
            .put("_readOnly", entry.path("readonly").booleanValue())
            .put("_alterCase", entry.path("force_caps").booleanValue() ? "Uppercase" : "None")
            .put("_maxLength", length.intValue());
        return new Mapping(capture, configuration);
    }

    private static boolean isSingleCell(JsonNode row) {
        return row.isArray() && row.size() == 1;
    }

    private static void require(boolean condition) {
        if (!condition) {
            throw new IllegalArgumentException("Input does not match the captured LPN-entry screen.");
        }
    }

    record Mapping(JsonNode capture, JsonNode configuration) {}
}
