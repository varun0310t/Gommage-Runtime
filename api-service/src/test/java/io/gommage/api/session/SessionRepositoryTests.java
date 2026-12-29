package io.gommage.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import io.gommage.api.TestKey;
import io.gommage.api.TestcontainersConfiguration;
import io.gommage.api.auth.Caller;
import io.gommage.api.auth.FilesKeys;
import io.gommage.common.session.NetworkLevel;
import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.SessionStatus;
import io.gommage.jobstore.Session;
import io.gommage.jobstore.SessionRepository;
import io.gommage.jobstore.Worker;
import io.gommage.jobstore.WorkerLoad;
import io.gommage.jobstore.WorkerRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/**
 * The queries live in job-store, which has no test setup of its own, so the API's tests cover them.
 *
 * <p>The lost-worker check runs only after an hour, or it could end the sessions these tests set up
 * on workers that have no row, or an old one.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "gommage.workers.lost-check-every=1h")
class SessionRepositoryTests {

    private static final String URL = "http://localhost:8081";
    private static final String KEY = "any-key";
    private static final int SESSION_MEMORY_MB = 10_000;
    /** A small session's memory and /workspace. */
    private static final int SMALL_MB = 768;

    // PostgreSQL keeps microseconds, so a value read back only equals one cut to that.
    private final Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);

    @Autowired
    private TestKey testKey;

    @Autowired
    private WorkerRepository workers;

    @Autowired
    private SessionRepository sessions;

    @BeforeEach
    void startEmpty() {
        sessions.deleteAll();
        workers.deleteAll();
    }

    @Test
    void registeringAgainReplacesTheWorkersRow() {
        workers.register("w1", URL, "old-key", 4, SESSION_MEMORY_MB, NetworkLevel.OFF, now.minusSeconds(60));
        workers.register("w1", "http://localhost:9091", "new-key", 8, 4096, NetworkLevel.OFF, now);

        Worker worker = workers.findById("w1").orElseThrow();
        assertThat(worker.getBaseUrl()).isEqualTo("http://localhost:9091");
        assertThat(worker.getAccessKey()).isEqualTo("new-key");
        assertThat(worker.getMaxSessions()).isEqualTo(8);
        assertThat(worker.getSessionMemoryMb()).isEqualTo(4096);
        assertThat(worker.getStartedAt()).isEqualTo(now);
        assertThat(worker.getLastSeenAt()).isEqualTo(now);
    }

    @Test
    void aHeartbeatMovesLastSeenForwardAndTellsWhenTheRowIsMissing() {
        workers.register("w1", URL, KEY, 4, SESSION_MEMORY_MB, NetworkLevel.OFF, now.minusSeconds(10));

        assertThat(workers.heartbeat("w1", now)).isEqualTo(1);
        assertThat(workers.findById("w1").orElseThrow().getLastSeenAt()).isEqualTo(now);
        // The worker registers again when this happens.
        assertThat(workers.heartbeat("not-registered", now)).isZero();
    }

    @Test
    void placementSkipsStaleAndFullWorkersAndPrefersTheLeastBusy() {
        workers.register("busy", URL, KEY, 4, SESSION_MEMORY_MB, NetworkLevel.OFF, now);
        workers.register("quiet", URL, KEY, 4, SESSION_MEMORY_MB, NetworkLevel.OFF, now);
        workers.register("full", URL, KEY, 1, SESSION_MEMORY_MB, NetworkLevel.OFF, now);
        workers.register("stale", URL, KEY, 4, SESSION_MEMORY_MB, NetworkLevel.OFF, now.minusSeconds(60));
        newSession("busy");
        newSession("busy");
        newSession("quiet");
        // Still STARTING, but it already takes the only place on this worker.
        newSession("full");
        // An ended session frees its place.
        sessions.end(newSession("quiet").getId(), SessionEndReason.CLOSED, now);

        assertThat(workers.findWithRoom(now.minusSeconds(15), SMALL_MB, NetworkLevel.OFF.orWider()))
                .extracting(
                        WorkerLoad::getId,
                        WorkerLoad::getBaseUrl,
                        WorkerLoad::getLiveSessions,
                        WorkerLoad::getUsedMemoryMb)
                .containsExactly(tuple("quiet", URL, 1L, 768L), tuple("busy", URL, 2L, 1536L));
    }

    @Test
    void placementSkipsWorkersWithoutTheMemoryAndPrefersTheOneWithTheMostLeft() {
        workers.register("roomy", URL, KEY, 8, 4000, NetworkLevel.OFF, now);
        workers.register("tight", URL, KEY, 8, 2000, NetworkLevel.OFF, now);
        workers.register("used-up", URL, KEY, 8, 1000, NetworkLevel.OFF, now);
        // 1536 MB used and 2464 MB left: more than tight's 2000, though it has more sessions.
        newSession("roomy");
        newSession("roomy");
        // 768 MB used: a place is left, but not the memory for another.
        newSession("used-up");

        assertThat(workers.findWithRoom(now.minusSeconds(15), SMALL_MB, NetworkLevel.OFF.orWider()))
                .extracting(WorkerLoad::getId)
                .containsExactly("roomy", "tight");
        // A session that needs 2048 MB fits on roomy only.
        assertThat(workers.findWithRoom(now.minusSeconds(15), 2048, NetworkLevel.OFF.orWider()))
                .extracting(WorkerLoad::getId)
                .containsExactly("roomy");
    }

    @Test
    void placementTakesOnlyWorkersThatGiveTheSessionsNetwork() {
        workers.register("plain", URL, KEY, 8, 8000, NetworkLevel.OFF, now);
        workers.register("allowlist", URL, KEY, 8, 4000, NetworkLevel.ALLOWLIST, now);
        workers.register("public", URL, KEY, 8, 2000, NetworkLevel.PUBLIC, now);

        assertThat(workers.findWithRoom(now.minusSeconds(15), SMALL_MB, NetworkLevel.OFF.orWider()))
                .extracting(WorkerLoad::getId)
                .containsExactly("plain", "allowlist", "public");
        assertThat(workers.findWithRoom(now.minusSeconds(15), SMALL_MB, NetworkLevel.ALLOWLIST.orWider()))
                .extracting(WorkerLoad::getId)
                .containsExactly("allowlist", "public");
        assertThat(workers.findWithRoom(now.minusSeconds(15), SMALL_MB, NetworkLevel.PUBLIC.orWider()))
                .extracting(WorkerLoad::getId)
                .containsExactly("public");
        assertThat(workers.findById("allowlist").orElseThrow().getMaxNetwork()).isEqualTo(NetworkLevel.ALLOWLIST);
    }

    @Test
    void whetherAnyLiveWorkerGivesANetworkIsToldApartFromRoom() {
        workers.register("plain", URL, KEY, 8, 8000, NetworkLevel.OFF, now);
        workers.register("stale", URL, KEY, 8, 8000, NetworkLevel.PUBLIC, now.minusSeconds(60));

        assertThat(workers.existsByLastSeenAtAfterAndMaxNetworkIn(now.minusSeconds(15), NetworkLevel.ALLOWLIST.orWider()))
                .isFalse();
        workers.register("full", URL, KEY, 0, 0, NetworkLevel.ALLOWLIST, now);
        assertThat(workers.existsByLastSeenAtAfterAndMaxNetworkIn(now.minusSeconds(15), NetworkLevel.ALLOWLIST.orWider()))
                .isTrue();
    }

    @Test
    void aWorkerWithNoSessionsHasRoom() {
        workers.register("w1", URL, KEY, 4, SESSION_MEMORY_MB, NetworkLevel.OFF, now);

        assertThat(workers.findWithRoom(now.minusSeconds(15), SMALL_MB, NetworkLevel.OFF.orWider()))
                .extracting(WorkerLoad::getId, WorkerLoad::getLiveSessions, WorkerLoad::getUsedMemoryMb)
                .containsExactly(tuple("w1", 0L, 0L));
    }

    @Test
    void aSessionKeepsItsNetworkItsSizeAndTheNumbersItStoodFor() {
        UUID id = sessions.save(new Session(
                        testKey.caller().accountId(),
                        testKey.caller().keyName(),
                        FilesKeys.newKey(),
                        "python-pip",
                        NetworkLevel.ALLOWLIST,
                        List.of("pypi.org", "*.pythonhosted.org"),
                        "medium",
                        1000,
                        1024,
                        512,
                        128,
                        300,
                        1800,
                        "w1"))
                .getId();

        Session session = reload(id);
        assertThat(session.getNetwork()).isEqualTo(NetworkLevel.ALLOWLIST);
        assertThat(session.getAllowedHosts()).containsExactly("pypi.org", "*.pythonhosted.org");
        assertThat(session.getSize()).isEqualTo("medium");
        assertThat(session.getCpuMillicores()).isEqualTo(1000);
        assertThat(session.getMemoryMb()).isEqualTo(1024);
        assertThat(session.getWorkspaceMb()).isEqualTo(512);
        assertThat(session.getProcesses()).isEqualTo(128);
        assertThat(session.getIdleTimeoutSec()).isEqualTo(300);
        assertThat(session.getMaxLifetimeSec()).isEqualTo(1800);
    }

    @Test
    void aSessionIsActivatedOnlyOnce() {
        Session session = newSession("w1");

        assertThat(sessions.activate(session.getId(), "container-1", now)).isEqualTo(1);
        assertThat(sessions.activate(session.getId(), "container-2", now)).isZero();

        Session active = reload(session.getId());
        assertThat(active.getStatus()).isEqualTo(SessionStatus.ACTIVE);
        assertThat(active.getContainerId()).isEqualTo("container-1");
        assertThat(active.getLastUsedAt()).isEqualTo(now);
        assertThat(active.expiresAt()).isEqualTo(active.getCreatedAt().plusSeconds(3600));
    }

    @Test
    void onlyAnActiveSessionIsTouched() {
        Session session = newSession("w1");
        assertThat(sessions.touch(session.getId(), now)).isZero();

        sessions.activate(session.getId(), "container-1", now.minusSeconds(30));
        assertThat(sessions.touch(session.getId(), now)).isEqualTo(1);
        assertThat(reload(session.getId()).getLastUsedAt()).isEqualTo(now);
    }

    @Test
    void theFirstEndWinsAndNothingChangesAfterIt() {
        Session session = newSession("w1");
        sessions.activate(session.getId(), "container-1", now);

        assertThat(sessions.end(session.getId(), SessionEndReason.IDLE_TIMEOUT, now)).isEqualTo(1);
        assertThat(sessions.end(session.getId(), SessionEndReason.CLOSED, now.plusSeconds(5))).isZero();
        assertThat(sessions.touch(session.getId(), now.plusSeconds(5))).isZero();

        Session ended = reload(session.getId());
        assertThat(ended.getStatus()).isEqualTo(SessionStatus.ENDED);
        assertThat(ended.getEndReason()).isEqualTo(SessionEndReason.IDLE_TIMEOUT);
        assertThat(ended.getEndedAt()).isEqualTo(now);
    }

    @Test
    void aStartingSessionCanEndWithoutEverBecomingActive() {
        Session session = newSession("w1");

        assertThat(sessions.end(session.getId(), SessionEndReason.START_FAILED, now)).isEqualTo(1);
        // The worker's answer came too late: the session stays ended.
        assertThat(sessions.activate(session.getId(), "container-1", now)).isZero();

        Session ended = reload(session.getId());
        assertThat(ended.getEndReason()).isEqualTo(SessionEndReason.START_FAILED);
        assertThat(ended.getContainerId()).isNull();
    }

    @Test
    void endingAllOfAWorkersSessionsLeavesOtherWorkersAlone() {
        Session first = newSession("w1");
        sessions.activate(first.getId(), "container-1", now);
        newSession("w1");
        Session other = newSession("w2");

        assertThat(sessions.endAllOfWorker("w1", SessionEndReason.WORKER_LOST, now)).isEqualTo(2);

        assertThat(sessions.findLiveIdsOfWorker("w1")).isEmpty();
        assertThat(sessions.findLiveIdsOfWorker("w2")).containsExactly(other.getId());
        assertThat(reload(first.getId()).getEndReason()).isEqualTo(SessionEndReason.WORKER_LOST);
    }

    @Test
    void sessionsOnLostWorkersEndAsWorkerLost() {
        workers.register("alive", URL, KEY, 4, SESSION_MEMORY_MB, NetworkLevel.OFF, now);
        workers.register("lost", URL, KEY, 4, SESSION_MEMORY_MB, NetworkLevel.OFF, now.minusSeconds(60));
        Session onAlive = newSession("alive");
        Session onLost = newSession("lost");
        sessions.activate(onLost.getId(), "container-1", now.minusSeconds(60));
        Session closedOnLost = newSession("lost");
        sessions.end(closedOnLost.getId(), SessionEndReason.CLOSED, now.minusSeconds(30));
        // A worker whose row is gone counts as lost too.
        Session onUnknown = newSession("never-registered");

        assertThat(sessions.endOnLostWorkers(now.minusSeconds(15), now)).isEqualTo(2);

        assertThat(reload(onAlive.getId()).getStatus()).isEqualTo(SessionStatus.STARTING);
        assertThat(reload(onLost.getId()).getEndReason()).isEqualTo(SessionEndReason.WORKER_LOST);
        assertThat(reload(onLost.getId()).getEndedAt()).isEqualTo(now);
        assertThat(reload(closedOnLost.getId()).getEndReason()).isEqualTo(SessionEndReason.CLOSED);
        assertThat(reload(onUnknown.getId()).getEndReason()).isEqualTo(SessionEndReason.WORKER_LOST);
    }

    private Session newSession(String workerId) {
        Caller owner = testKey.caller();
        return sessions.save(new Session(owner.accountId(), owner.keyName(), FilesKeys.newKey(), "python",
                NetworkLevel.OFF, List.of(), "small", 500, 512, 256, 64, 600, 3600, workerId));
    }

    private Session reload(UUID id) {
        return sessions.findById(id).orElseThrow();
    }
}
