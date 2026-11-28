package com.wms.platform.rf;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

final class InMemoryRfSessionStore implements RfSessionStore {
    private static final Duration EXPIRATION_RETENTION = Duration.ofMinutes(1);
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final int capacity;
    private final int ownerLimit;

    InMemoryRfSessionStore(int capacity, int ownerLimit) {
        if (capacity < 1 || ownerLimit < 1 || ownerLimit > capacity) {
            throw new IllegalArgumentException("Invalid mock RF session capacity.");
        }
        this.capacity = capacity;
        this.ownerLimit = ownerLimit;
    }

    @Override
    public synchronized boolean add(Session session, Instant now) {
        prune(now);
        if (sessions.size() >= capacity || activeCount(session.owner(), now) >= ownerLimit) {
            return false;
        }
        return sessions.putIfAbsent(session.id(), session) == null;
    }

    @Override
    public synchronized Optional<Session> find(UUID id, String owner, Instant now) {
        prune(now);
        return owned(id, owner);
    }

    @Override
    public synchronized Optional<Session> remove(UUID id, String owner, Instant now) {
        prune(now);
        Optional<Session> existing = owned(id, owner);
        existing.ifPresent(session -> sessions.remove(id));
        return existing;
    }

    @Override
    public synchronized boolean hasActiveSession(String owner, Instant now) {
        prune(now);
        return activeCount(owner, now) > 0;
    }

    @Override
    public synchronized boolean replace(Session current, Session updated, Instant now) {
        prune(now);
        return sessions.replace(current.id(), current, updated);
    }

    private Optional<Session> owned(UUID id, String owner) {
        return Optional.ofNullable(sessions.get(id)).filter(session -> session.owner().equals(owner));
    }

    private long activeCount(String owner, Instant now) {
        return sessions.values().stream()
            .filter(session -> session.owner().equals(owner) && !session.isExpired(now)).count();
    }

    private void prune(Instant now) {
        sessions.values().removeIf(session -> !now.isBefore(session.expiresAt().plus(EXPIRATION_RETENTION)));
        sessions.replaceAll((id, session) -> session.isExpired(now) && session.providerSession() != null
            ? session.discardProviderState() : session);
    }
}
