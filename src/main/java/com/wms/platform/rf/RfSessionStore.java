package com.wms.platform.rf;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

interface RfSessionStore {
    boolean add(Session session, Instant now);

    Optional<Session> find(UUID id, String owner, Instant now);

    Optional<Session> remove(UUID id, String owner, Instant now);

    boolean hasActiveSession(String owner, Instant now);

    boolean replace(Session current, Session updated, Instant now);

    record Session(UUID id, String owner, long connectionId, Instant createdAt, Instant expiresAt,
                   RfSessionAdapter.StartedSession providerSession) {
        boolean isExpired(Instant now) {
            return providerSession == null || !now.isBefore(expiresAt);
        }

        Session discardProviderState() {
            return withProviderState(null);
        }

        Session withProviderState(RfSessionAdapter.StartedSession providerState) {
            return new Session(id, owner, connectionId, createdAt, expiresAt, providerState);
        }
    }
}
