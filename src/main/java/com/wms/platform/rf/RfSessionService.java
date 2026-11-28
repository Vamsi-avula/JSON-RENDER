package com.wms.platform.rf;

import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.GONE;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.TOO_MANY_REQUESTS;
import static org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;

final class RfSessionService {
    private final RfSessionAdapter adapter;
    private final RfSessionStore store;
    private final Clock clock;
    private final Duration ttl;
    private final PutawayDispatchGuard dispatchGuard;
    private final ReentrantLock oracleRequestLock = new ReentrantLock();
    private volatile boolean needsOracleReconciliation;

    RfSessionService(RfSessionAdapter adapter, RfSessionStore store, Clock clock, Duration ttl,
                     PutawayDispatchGuard dispatchGuard) {
        if (ttl.isZero() || ttl.isNegative() || ttl.compareTo(Duration.ofHours(24)) > 0) {
            throw new IllegalArgumentException("RF session lifetime must be between 1 second and 24 hours.");
        }
        this.adapter = adapter;
        this.store = store;
        this.clock = clock;
        this.ttl = ttl;
        this.dispatchGuard = dispatchGuard;
    }

    Opened open(String owner, long connectionId) {
        if (!adapter.supports(connectionId, owner)) {
            throw new RfSessionProblem(NOT_FOUND, "CONNECTION_NOT_FOUND", "RF connection is unavailable.");
        }
        return adapter.mode() == RfSessionAdapter.Mode.ORACLE_TEST
            ? openOracle(owner, connectionId) : create(owner, connectionId);
    }

    private Opened openOracle(String owner, long connectionId) {
        return oracleOperation(() -> {
            requireOracleReady();
            if (store.hasActiveSession(owner, clock.instant())) {
                throw new RfSessionProblem(CONFLICT, "ORACLE_SESSION_ALREADY_OPEN", "An application RF session is already open.");
            }
            return create(owner, connectionId);
        });
    }

    Opened confirmReplacement(String owner, UUID id, int screenRevision) {
        return transition(owner, id, screenRevision, adapter::confirmReplacement);
    }

    Opened selectMenuItem(String owner, UUID id, int screenRevision, int choice) {
        return transition(owner, id, screenRevision, current -> {
            if (current.screen().menuItems().stream().noneMatch(item -> Integer.valueOf(choice).equals(item.choice()))) {
                throw new RfSessionProblem(CONFLICT, "MENU_CHOICE_UNAVAILABLE", "This menu choice is unavailable.");
            }
            return adapter.selectMenuItem(current, choice);
        });
    }

    Opened submitPutawayEntry(String owner, UUID id, int revision, String input) {
        return onCurrentScreen(owner, id, revision, current -> {
            var screen = current.providerSession().screen();
            String value = putawayValue(screen, input);
            boolean dispatchesMove = screen.putawayStep() == RfSessionAdapter.PutawayStep.LOCATION
                && adapter.mode() == RfSessionAdapter.Mode.ORACLE_TEST;
            if (dispatchesMove) {
                dispatchGuard.reserve(current.connectionId(), id, revision);
            }
            var next = save(current, adapter.submitPutawayEntry(current.providerSession(), value));
            if (dispatchesMove) {
                dispatchGuard.release(current.connectionId(), id, revision);
            }
            return opened(next);
        });
    }

    private static String putawayValue(RfSessionAdapter.Screen screen, String input) {
        var step = screen.putawayStep();
        if (step == null || screen.configuration() == null) {
            throw new RfSessionProblem(CONFLICT, "PUTAWAY_ENTRY_UNAVAILABLE", "This screen has no putaway input.");
        }
        var field = screen.configuration().at("/children/0/children/0/properties");
        int limit = field.path("_maxLength").asInt(0);
        if (!step.fieldId().equals(field.path("id").asText()) || !field.path("_readOnly").isBoolean()
            || field.path("_readOnly").asBoolean() || limit < 1) {
            throw new RfSessionProblem(CONFLICT, "PUTAWAY_ENTRY_UNAVAILABLE", "This putaway input is unavailable.");
        }
        String value = input.strip();
        if ("Uppercase".equals(field.path("_alterCase").asText())) {
            value = value.toUpperCase(Locale.ROOT);
        }
        if (value.isEmpty() || value.codePointCount(0, value.length()) > limit
            || input.codePoints().anyMatch(Character::isISOControl)) {
            throw new RfSessionProblem(UNPROCESSABLE_ENTITY, "INVALID_PUTAWAY_VALUE", "Enter a valid value for this field.");
        }
        return value;
    }

    private Opened transition(String owner, UUID id, int revision,
                              Function<RfSessionAdapter.StartedSession, RfSessionAdapter.StartedSession> action) {
        return onCurrentScreen(owner, id, revision, current -> opened(save(current, action.apply(current.providerSession()))));
    }

    private Opened onCurrentScreen(String owner, UUID id, int revision,
                                   Function<RfSessionStore.Session, Opened> action) {
        active(owner, id);
        return oracleOperation(() -> {
            var current = active(owner, id);
            requireOracleReady();
            if (current.providerSession().screen().screenRevision() != revision) {
                throw new RfSessionProblem(CONFLICT, "STALE_SCREEN", "This action belongs to a previous RF screen.");
            }
            return action.apply(current);
        });
    }

    private RfSessionStore.Session save(RfSessionStore.Session current, RfSessionAdapter.StartedSession state) {
        var updated = current.withProviderState(state);
        if (!store.replace(current, updated, clock.instant())) {
            if (adapter.mode() == RfSessionAdapter.Mode.MOCK) {
                throw notFound();
            }
            throw new RfSessionProblem(CONFLICT, RfSessionProblem.ORACLE_OUTCOME_UNKNOWN,
                "Oracle may have processed the action. Check the Oracle TEST session before trying again.");
        }
        return updated;
    }

    private Opened opened(RfSessionStore.Session session) {
        return new Opened(metadata(session), session.providerSession().screen());
    }

    private <T> T oracleOperation(Supplier<T> operation) {
        if (!oracleRequestLock.tryLock()) {
            throw new RfSessionProblem(CONFLICT, "ORACLE_REQUEST_IN_PROGRESS", "An Oracle RF request is in progress.");
        }
        try {
            return operation.get();
        } catch (RfSessionProblem problem) {
            needsOracleReconciliation |= problem.requiresOracleReconciliation();
            throw problem;
        } finally {
            oracleRequestLock.unlock();
        }
    }

    private void requireOracleReady() {
        if (needsRecovery()) {
            throw new RfSessionProblem(CONFLICT, "ORACLE_RECOVERY_REQUIRED",
                "Check the existing Oracle TEST session before attempting another request.");
        }
    }

    private boolean needsRecovery() {
        return needsOracleReconciliation || (adapter.mode() == RfSessionAdapter.Mode.ORACLE_TEST && dispatchGuard.pending());
    }

    private Opened create(String owner, long connectionId) {
        var initial = adapter.initialize(connectionId, owner);
        Instant now = clock.instant();
        var entry = new RfSessionStore.Session(UUID.randomUUID(), owner, connectionId, now, now.plus(ttl), initial);
        if (!store.add(entry, now)) {
            if (adapter.mode() == RfSessionAdapter.Mode.ORACLE_TEST) {
                throw new RfSessionProblem(CONFLICT, RfSessionProblem.ORACLE_OUTCOME_UNKNOWN,
                    "The Oracle session may have started, but the application could not retain it.");
            }
            throw new RfSessionProblem(TOO_MANY_REQUESTS, "SESSION_LIMIT", "RF session limit reached.");
        }
        return new Opened(metadata(entry), initial.screen());
    }

    Metadata get(String owner, UUID id) {
        return metadata(active(owner, id));
    }

    RfSessionAdapter.Screen screen(String owner, UUID id) {
        var current = active(owner, id).providerSession().screen();
        if (needsRecovery()) {
            return new RfSessionAdapter.Screen("RECOVERY", current.screenRevision(),
                "Check the Oracle TEST session", List.of(), null);
        }
        return current;
    }

    void close(String owner, UUID id) {
        if (adapter.mode() == RfSessionAdapter.Mode.ORACLE_TEST) {
            store.find(id, owner, clock.instant()).orElseThrow(RfSessionService::notFound);
            oracleOperation(() -> store.remove(id, owner, clock.instant()).orElseThrow(RfSessionService::notFound));
        } else {
            store.remove(id, owner, clock.instant()).orElseThrow(RfSessionService::notFound);
        }
    }

    private RfSessionStore.Session active(String owner, UUID id) {
        Instant now = clock.instant();
        var session = store.find(id, owner, now).orElseThrow(RfSessionService::notFound);
        if (session.isExpired(now)) {
            throw new RfSessionProblem(GONE, "SESSION_EXPIRED", "Start a new RF session.");
        }
        return session;
    }

    private static RfSessionProblem notFound() {
        return new RfSessionProblem(NOT_FOUND, "SESSION_NOT_FOUND", "RF session was not found.");
    }

    private Metadata metadata(RfSessionStore.Session entry) {
        var screen = entry.providerSession().screen();
        String status = screen.dialog() == null ? "ACTIVE" : "AWAITING_DIALOG_RESPONSE";
        if (needsRecovery()) {
            status = "RECOVERY_REQUIRED";
        }
        return new Metadata(entry.id(), entry.connectionId(), adapter.mode().name(), status,
            screen.screenRevision(), entry.createdAt(), entry.expiresAt());
    }

    record Metadata(UUID sessionId, long connectionId, String mode, String status, int screenRevision,
                    Instant createdAt, Instant expiresAt) {}

    record Opened(Metadata session, RfSessionAdapter.Screen screen) {}
}
