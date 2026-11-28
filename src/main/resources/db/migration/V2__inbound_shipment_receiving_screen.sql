CREATE TABLE rf_screen_configuration (
    screen_id text PRIMARY KEY,
    configuration jsonb NOT NULL CHECK (jsonb_typeof(configuration) = 'object')
);

INSERT INTO rf_screen_configuration (screen_id, configuration)
VALUES ('INBOUND_SHIPMENT_RECEIVING_ENTRY', $configuration$
{
  "type": "Page",
  "properties": {"id": "INBOUND_SHIPMENT_RECEIVING_ENTRY", "title": "Inbound Shipment Receiving"},
  "children": [{
    "type": "Content",
    "zone": "content",
    "children": [
      {"type": "TextInput", "properties": {"id": "dock", "label": "Dock:", "_maxLength": 20,
        "_required": false, "_readOnly": false, "_alterCase": "Uppercase", "_barcode": false}},
      {"type": "TextInput", "properties": {"id": "shipment", "label": "Shipment:", "_maxLength": 30,
        "_required": false, "_readOnly": false, "_alterCase": "Uppercase", "_barcode": true}},
      {"type": "TextInput", "properties": {"id": "trailer", "label": "Trailer:", "_maxLength": 30,
        "_required": false, "_readOnly": false, "_alterCase": "Uppercase", "_barcode": true}},
      {"type": "TextInput", "properties": {"id": "shipmentType", "label": "Shpmt Type:", "_maxLength": 20,
        "_required": false, "_readOnly": true, "_alterCase": "None", "_barcode": false}},
      {"type": "TextInput", "properties": {"id": "lpn", "label": "LPN:", "_maxLength": 30,
        "_required": true, "_readOnly": false, "_alterCase": "Uppercase", "_barcode": true}}
    ]
  }]
}
$configuration$::jsonb);
