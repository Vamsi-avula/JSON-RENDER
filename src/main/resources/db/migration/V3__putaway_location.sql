INSERT INTO rf_screen_configuration (screen_id, configuration)
VALUES ('USER_DIRECTED_PUTAWAY_LOCATION_ENTRY', $configuration$
{
  "type": "Page",
  "properties": {"id": "USER_DIRECTED_PUTAWAY_LOCATION_ENTRY", "title": "User Directed Putaway"},
  "children": [{"type": "Content", "zone": "content", "children": [{
    "type": "TextInput",
    "properties": {"id": "location", "label": "Locn:", "_maxLength": 100,
      "_required": true, "_readOnly": false, "_alterCase": "Uppercase", "_barcode": true}
  }]}]
}
$configuration$::jsonb);

CREATE TABLE oracle_putaway_pending (
    connection_id bigint PRIMARY KEY,
    session_id uuid NOT NULL,
    screen_revision integer NOT NULL CHECK (screen_revision > 0),
    started_at timestamptz NOT NULL DEFAULT now()
);
