package io.gommage.worker;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.gommage.sandbox.SandboxProperties;
import io.gommage.sandbox.SessionNetworks;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EgressCheckTests {

    private final SessionNetworks networks = mock(SessionNetworks.class);

    @Test
    void withEgressOffDockerIsNotAsked() {
        new EgressCheck(networks, properties(false)).afterSingletonsInstantiated();

        verifyNoInteractions(networks);
    }

    @Test
    void withEgressOnTheWorkerStartsOnlyIfDockerCanSealANetwork() {
        new EgressCheck(networks, properties(true)).afterSingletonsInstantiated();
        verify(networks).checkIsolatedMode();

        doThrow(new IllegalStateException("This Docker cannot seal session networks")).when(networks).checkIsolatedMode();

        assertThatThrownBy(() -> new EgressCheck(networks, properties(true)).afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cannot seal");
    }

    private static SandboxProperties properties(boolean egressEnabled) {
        return new SandboxProperties(
                Path.of("/unused").toAbsolutePath(),
                null,
                Map.of(),
                1024 * 1024,
                64,
                64,
                256,
                new SandboxProperties.Sessions(Map.of()),
                new SandboxProperties.Egress(
                        egressEnabled, false, "10.250.0.0/16", 28, "gommage-egress", "gommage-egress-proxy", 3128, 64, List.of()));
    }
}
