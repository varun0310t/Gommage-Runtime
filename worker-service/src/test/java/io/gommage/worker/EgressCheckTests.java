package io.gommage.worker;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.gommage.sandbox.SandboxProperties;
import io.gommage.sandbox.SessionNetworks;
import io.gommage.sandbox.SessionProxies;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class EgressCheckTests {

    private final SessionNetworks networks = mock(SessionNetworks.class);
    private final SessionProxies proxies = mock(SessionProxies.class);

    @Test
    void withEgressOffDockerIsNotAsked() {
        check(false);

        verifyNoInteractions(networks, proxies);
    }

    @Test
    void withEgressOnTheWorkerChecksDockerAndTheProxyImageThenMakesTheSharedNetwork() {
        check(true);

        InOrder order = inOrder(networks, proxies);
        order.verify(networks).checkIsolatedMode();
        order.verify(proxies).checkImage();
        order.verify(networks).ensureEgressNetwork();
    }

    @Test
    void aDockerThatCannotSealANetworkStopsTheWorker() {
        doThrow(new IllegalStateException("This Docker cannot seal session networks")).when(networks).checkIsolatedMode();

        assertThatThrownBy(() -> check(true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cannot seal");
        verify(networks, never()).ensureEgressNetwork();
    }

    @Test
    void aMissingProxyImageStopsTheWorker() {
        doThrow(new IllegalStateException("Build it with ./gradlew sandboxImages")).when(proxies).checkImage();

        assertThatThrownBy(() -> check(true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("sandboxImages");
        verify(networks, never()).ensureEgressNetwork();
    }

    private void check(boolean egressEnabled) {
        new EgressCheck(networks, proxies, properties(egressEnabled)).afterSingletonsInstantiated();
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
                        egressEnabled, false, "10.250.0.0/16", 28, "gommage-egress", "gommage-egress-proxy", 3128, 64, List.of(), 32));
    }
}
