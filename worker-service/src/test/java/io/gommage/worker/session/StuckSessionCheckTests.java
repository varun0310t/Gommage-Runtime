package io.gommage.worker.session;

import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import io.gommage.common.session.NetworkLevel;
import io.gommage.common.session.StartSessionRequest;
import io.gommage.jobstore.Worker;
import io.gommage.jobstore.WorkerRepository;
import io.gommage.sandbox.SessionSandbox;
import io.gommage.worker.TestcontainersConfiguration;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * A session check that gets stuck, here on a Docker call that never answers, must not stop the
 * heartbeat: the API would count the worker as gone and end every session it holds. Nor may the
 * next checks pile up behind it. The session sandbox is a mock, so no container is started.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class StuckSessionCheckTests {

    private static final String WORKER_ID = "stuck-check-test-worker";

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("gommage.worker.id", () -> WORKER_ID);
        registry.add("gommage.worker.heartbeat-every", () -> "1s");
        registry.add("gommage.worker.session-check-every", () -> "1s");
        registry.add(
                "gommage.sandbox.jobs-dir",
                () -> Path.of("build", "test-stuck-check-jobs").toAbsolutePath().toString());
    }

    @MockitoBean
    private SessionSandbox sandbox;

    @Autowired
    private Sessions sessions;

    @Autowired
    private WorkerRepository workers;

    /** Lets the stuck check go once the test is over. */
    private final CountDownLatch unstick = new CountDownLatch(1);

    @AfterEach
    void unstick() {
        unstick.countDown();
    }

    @Test
    void aStuckSessionCheckHoldsUpNeitherTheHeartbeatNorAnotherCheck() throws Exception {
        AtomicInteger checks = new AtomicInteger();
        when(sandbox.start(any())).thenReturn("no-such-container");
        when(sandbox.isRunning(any())).thenAnswer(call -> {
            checks.incrementAndGet();
            unstick.await();
            return true;
        });
        sessions.start(new StartSessionRequest(
                UUID.randomUUID(), "python", NetworkLevel.OFF, List.of(), 500, 256, 16, 64, 600, 600));
        await().atMost(Duration.ofSeconds(10)).until(() -> checks.get() == 1);

        Instant seenWhenStuck = lastSeen();
        await().atMost(Duration.ofSeconds(5)).until(() -> lastSeen().isAfter(seenWhenStuck));

        // The checks that came due since then saw the stuck one and left it alone.
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(3)).until(() -> checks.get() == 1);
    }

    private Instant lastSeen() {
        return workers.findById(WORKER_ID).map(Worker::getLastSeenAt).orElse(Instant.EPOCH);
    }
}
