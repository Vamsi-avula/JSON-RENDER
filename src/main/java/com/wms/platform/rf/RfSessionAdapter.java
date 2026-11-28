package com.wms.platform.rf;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

interface RfSessionAdapter {
    String INBOUND = "Inbound";
    String PUTAWAY = "User Directed Putaway";
    String RECEIVING = "Inbound Shipment Receiving";

    Mode mode();

    boolean supports(long connectionId, String authenticatedUser);

    StartedSession initialize(long connectionId, String authenticatedUser);

    StartedSession selectMenuItem(StartedSession session, int choice);

    StartedSession submitPutawayEntry(StartedSession session, String value);

    default StartedSession confirmReplacement(StartedSession session) {
        throw new RfSessionProblem(org.springframework.http.HttpStatus.CONFLICT,
            "ORACLE_CONFIRMATION_UNAVAILABLE", "This session cannot confirm an Oracle replacement prompt.");
    }

    enum Mode { MOCK, ORACLE_TEST }

    record StartedSession(String providerHandle, Long clientId, Screen screen, MenuContext menuContext) {
        @Override
        public String toString() {
            return "StartedSession[provider context redacted]";
        }
    }

    record Screen(String responseType, int screenRevision, String title, List<MenuItem> menuItems, Dialog dialog,
                  JsonNode configuration, PutawayStep putawayStep, List<Detail> details, String notice) {
        public Screen {
            menuItems = List.copyOf(menuItems);
            details = List.copyOf(details);
        }

        Screen(String responseType, int screenRevision, String title, List<MenuItem> menuItems, Dialog dialog) {
            this(responseType, screenRevision, title, menuItems, dialog, null);
        }

        Screen(String responseType, int screenRevision, String title, List<MenuItem> menuItems, Dialog dialog,
               JsonNode configuration) {
            this(responseType, screenRevision, title, menuItems, dialog, configuration, null, List.of(), null);
        }

        static Screen putaway(int revision, JsonNode configuration, PutawayStep step, List<Detail> details, String notice) {
            return new Screen("SCREEN", revision, PUTAWAY, List.of(), null, configuration, step, details, notice);
        }
    }

    enum PutawayStep {
        LPN("textLPN", "iblpn"), LOCATION("location", "locn-barcode");

        private final String fieldId;
        private final String tag;

        PutawayStep(String fieldId, String tag) {
            this.fieldId = fieldId;
            this.tag = tag;
        }

        String fieldId() { return fieldId; }
        String tag() { return tag; }
    }

    record Detail(String label, String value) {}

    // A choice is the item position in this application screen. Oracle indexes stay in MenuContext.
    record MenuItem(String label, Integer choice) {}

    static List<MenuItem> menuItems(List<String> labels, Set<String> enabledLabels) {
        var uniqueLabels = enabledLabels.stream().filter(label -> Collections.frequency(labels, label) == 1)
            .collect(Collectors.toSet());
        return IntStream.range(0, labels.size())
            .mapToObj(i -> new MenuItem(labels.get(i), uniqueLabels.contains(labels.get(i)) ? i + 1 : null))
            .toList();
    }

    record Dialog(String type, String message, boolean required, boolean allowCancel, boolean canRespond) {}

    record MenuContext(String focusedTag, List<String> optionIndexes) {
        public MenuContext {
            optionIndexes = List.copyOf(optionIndexes);
        }
    }
}
