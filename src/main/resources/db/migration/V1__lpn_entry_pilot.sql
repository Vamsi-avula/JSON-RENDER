CREATE TABLE lpn_pilot_capture (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    capture_hash text NOT NULL UNIQUE CHECK (capture_hash ~ '^[0-9a-f]{64}$'),
    payload jsonb NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    captured_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE lpn_pilot_configuration (
    version_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    capture_id bigint NOT NULL REFERENCES lpn_pilot_capture (id),
    schema_revision text NOT NULL,
    configuration_hash text NOT NULL CHECK (configuration_hash ~ '^[0-9a-f]{64}$'),
    payload jsonb NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (schema_revision, configuration_hash)
);

CREATE INDEX lpn_pilot_configuration_capture_idx ON lpn_pilot_configuration (capture_id);
