package io.gommage.worker;

import io.gommage.sandbox.SandboxProperties;
import io.gommage.sandbox.SessionNetworks;
import io.gommage.sandbox.SessionProxies;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * With egress on, stops the worker from starting where it could not give sessions network access
 * safely: on a Docker that cannot seal a session's network, or without the proxy image. Falling
 * back to a plain internal network would leave its gateway reachable, and on a Linux server that
 * gateway is the host. Also creates the network the proxies share, if it is missing.
 */
@Component
public class EgressCheck implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(EgressCheck.class);

    private final SessionNetworks networks;
    private final SessionProxies proxies;
    private final SandboxProperties.Egress egress;

    public EgressCheck(SessionNetworks networks, SessionProxies proxies, SandboxProperties properties) {
        this.networks = networks;
        this.proxies = proxies;
        this.egress = properties.egress();
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (!egress.enabled()) {
            return;
        }
        networks.checkIsolatedMode();
        proxies.checkImage();
        networks.ensureEgressNetwork();
        log.info(
                "Sessions may get network access{}: each in a sealed network from {}",
                egress.allowPublic() ? ", PUBLIC included" : ", ALLOWLIST only",
                egress.subnetPool());
    }
}
