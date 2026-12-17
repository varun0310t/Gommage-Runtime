package io.gommage.worker.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.gommage.common.session.NetworkLevel;
import io.gommage.common.session.StartSessionRequest;
import io.gommage.jobstore.SessionRepository;
import io.gommage.sandbox.SandboxException;
import io.gommage.sandbox.SandboxProperties;
import io.gommage.sandbox.SandboxProperties.Environment;
import io.gommage.sandbox.SandboxProperties.ExecKind;
import io.gommage.sandbox.SessionSandbox;
import io.gommage.sandbox.SessionSpec;
import io.gommage.worker.WorkerProperties;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Which network levels this worker takes, by its egress settings. The sandbox is a mock. */
class SessionNetworkLevelTests {

    private static final String WORKER_ID = "level-test-worker";

    private final SessionSandbox sandbox = mock(SessionSandbox.class);

    @Test
    void withEgressOffNoNetworkedSessionStarts() {
        Sessions sessions = sessions(false, false);

        assertThatThrownBy(() -> sessions.start(request(NetworkLevel.ALLOWLIST, List.of("pypi.org"))))
                .isInstanceOf(NetworkUnavailableException.class)
                .hasMessage("Worker " + WORKER_ID + " cannot give sessions ALLOWLIST network access");
        assertThatThrownBy(() -> sessions.start(request(NetworkLevel.PUBLIC, List.of())))
                .isInstanceOf(NetworkUnavailableException.class);
        verifyNoInteractions(sandbox);
    }

    @Test
    void withEgressOnAnAllowlistSessionStartsWithItsHosts() throws SandboxException {
        Sessions sessions = sessions(true, false);

        sessions.start(request(NetworkLevel.ALLOWLIST, List.of("pypi.org", "*.pythonhosted.org")));

        SessionSpec spec = startedSpec();
        assertThat(spec.network()).isEqualTo(NetworkLevel.ALLOWLIST);
        assertThat(spec.allowedHosts()).containsExactly("pypi.org", "*.pythonhosted.org");
    }

    @Test
    void thePublicInternetAlsoNeedsAllowPublic() throws SandboxException {
        assertThatThrownBy(() -> sessions(true, false).start(request(NetworkLevel.PUBLIC, List.of())))
                .isInstanceOf(NetworkUnavailableException.class)
                .hasMessage("Worker " + WORKER_ID + " cannot give sessions PUBLIC network access");
        verifyNoInteractions(sandbox);

        sessions(true, true).start(request(NetworkLevel.PUBLIC, List.of()));

        assertThat(startedSpec().network()).isEqualTo(NetworkLevel.PUBLIC);
    }

    @Test
    void aSessionWithoutNetworkStartsWhateverTheSettings() throws SandboxException {
        sessions(false, false).start(request(NetworkLevel.OFF, List.of()));

        assertThat(startedSpec().network()).isEqualTo(NetworkLevel.OFF);
    }

    private Sessions sessions(boolean egressEnabled, boolean allowPublic) {
        try {
            when(sandbox.start(any())).thenReturn("container-id");
        } catch (SandboxException e) {
            throw new AssertionError(e);
        }
        SandboxProperties sandboxProperties = new SandboxProperties(
                Path.of("/unused").toAbsolutePath(),
                null,
                Map.of(),
                1024 * 1024,
                64,
                64,
                256,
                new SandboxProperties.Sessions(Map.of(
                        "python", new Environment("sandbox-python", Map.of("python", new ExecKind("py", List.of("python")))))),
                new SandboxProperties.Egress(
                        egressEnabled,
                        allowPublic,
                        "10.250.0.0/16",
                        28,
                        "gommage-egress",
                        "gommage-egress-proxy",
                        3128,
                        64,
                        List.of(), 32));
        WorkerProperties workerProperties = new WorkerProperties(
                WORKER_ID, 1, null, 8, 3072, Duration.ofSeconds(5), Duration.ofSeconds(30), 4);
        return new Sessions(sandbox, mock(SessionRepository.class), sandboxProperties, workerProperties);
    }

    private static StartSessionRequest request(NetworkLevel network, List<String> allowedHosts) {
        return new StartSessionRequest(UUID.randomUUID(), "python", network, allowedHosts, 500, 256, 16, 64, 600, 600);
    }

    private SessionSpec startedSpec() throws SandboxException {
        ArgumentCaptor<SessionSpec> spec = ArgumentCaptor.forClass(SessionSpec.class);
        verify(sandbox).start(spec.capture());
        return spec.getValue();
    }
}
