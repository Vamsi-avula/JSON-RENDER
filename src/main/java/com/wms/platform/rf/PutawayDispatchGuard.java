package com.wms.platform.rf;

import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
@Profile("dev & !prod")
class PutawayDispatchGuard {
    private final JdbcClient db;

    PutawayDispatchGuard(JdbcClient db) {
        this.db = db;
    }

    boolean pending() {
        return db.sql("SELECT EXISTS (SELECT 1 FROM oracle_putaway_pending)").query(Boolean.class).single();
    }

    void reserve(long connectionId, UUID sessionId, int revision) {
        int inserted = db.sql("""
            INSERT INTO oracle_putaway_pending (connection_id, session_id, screen_revision)
            VALUES (:connection, :session, :revision) ON CONFLICT DO NOTHING
            """).param("connection", connectionId).param("session", sessionId).param("revision", revision).update();
        if (inserted != 1) {
            throw new RfSessionProblem(HttpStatus.CONFLICT, "ORACLE_RECOVERY_REQUIRED",
                "Check the existing Oracle TEST session before attempting another request.");
        }
    }

    void release(long connectionId, UUID sessionId, int revision) {
        db.sql("""
            DELETE FROM oracle_putaway_pending
            WHERE connection_id = :connection AND session_id = :session AND screen_revision = :revision
            """).param("connection", connectionId).param("session", sessionId).param("revision", revision).update();
    }
}
