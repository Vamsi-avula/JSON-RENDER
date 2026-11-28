package com.wms.platform.pilot;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("dev & !prod")
public class LpnEntryPilot {
    private static final String SCHEMA_REVISION = "flexi-inferred-1";

    private final ObjectMapper json;
    private final JdbcClient db;
    private final LpnEntryMapper mapper;
    private final JsonSchema schema;

    LpnEntryPilot(ObjectMapper json, JdbcClient db, LpnEntryMapper mapper) throws IOException {
        this.json = json;
        this.db = db;
        this.mapper = mapper;
        try (var input = new ClassPathResource("schemas/flexi-page.schema.json").getInputStream()) {
            this.schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
                .getSchema(json.readTree(input));
        }
    }

    @Transactional
    public SavedConfiguration importCapture(JsonNode source) {
        var mapping = mapper.map(source);
        if (!schema.validate(mapping.configuration()).isEmpty()) {
            throw new IllegalStateException("Generated LPN configuration failed schema validation.");
        }
        String capture = mapping.capture().toString();
        String captureHash = hash(capture);
        db.sql("""
            INSERT INTO lpn_pilot_capture (capture_hash, payload) VALUES (:hash, CAST(:payload AS jsonb))
            ON CONFLICT (capture_hash) DO NOTHING
            """).param("hash", captureHash).param("payload", capture).update();
        long captureId = db.sql("SELECT id FROM lpn_pilot_capture WHERE capture_hash = :hash")
            .param("hash", captureHash).query(Long.class).single();

        String page = mapping.configuration().toString();
        String pageHash = hash(page);
        db.sql("""
            INSERT INTO lpn_pilot_configuration (capture_id, schema_revision, configuration_hash, payload)
            VALUES (:captureId, :revision, :hash, CAST(:payload AS jsonb))
            ON CONFLICT (schema_revision, configuration_hash) DO NOTHING
            """).param("captureId", captureId).param("revision", SCHEMA_REVISION)
            .param("hash", pageHash).param("payload", page).update();
        return db.sql("""
            SELECT version_id, capture_id, schema_revision, payload FROM lpn_pilot_configuration
            WHERE schema_revision = :revision AND configuration_hash = :hash
            """).param("revision", SCHEMA_REVISION).param("hash", pageHash)
            .query((rs, row) -> saved(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4))).single();
    }

    Optional<SavedConfiguration> find(long versionId) {
        return db.sql("""
            SELECT version_id, capture_id, schema_revision, payload FROM lpn_pilot_configuration
            WHERE version_id = :id
            """).param("id", versionId)
            .query((rs, row) -> saved(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4))).optional();
    }

    public Optional<JsonNode> latestConfiguration() {
        return db.sql("""
            SELECT version_id, capture_id, schema_revision, payload FROM lpn_pilot_configuration
            WHERE schema_revision = :revision ORDER BY version_id DESC LIMIT 1
            """).param("revision", SCHEMA_REVISION)
            .query((rs, row) -> saved(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4)))
            .optional().map(SavedConfiguration::configuration);
    }

    public Optional<JsonNode> matchingConfiguration(JsonNode oraclePage) {
        String pageHash = hash(mapper.map(oraclePage).configuration().toString());
        return db.sql("""
            SELECT version_id, capture_id, schema_revision, payload FROM lpn_pilot_configuration
            WHERE schema_revision = :revision AND configuration_hash = :hash
            """).param("revision", SCHEMA_REVISION).param("hash", pageHash)
            .query((rs, row) -> saved(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4)))
            .optional().map(SavedConfiguration::configuration);
    }

    private SavedConfiguration saved(long versionId, long captureId, String revision, String payload) {
        try {
            return new SavedConfiguration(versionId, captureId, revision, json.readTree(payload));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored LPN configuration is unreadable.", e);
        }
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    record SavedConfiguration(long versionId, long captureId, String schemaRevision, JsonNode configuration) {}
}
