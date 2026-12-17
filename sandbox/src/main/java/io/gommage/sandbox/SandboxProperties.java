package io.gommage.sandbox;

import java.net.InetAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param jobsDir holds jobs/&lt;worker id&gt;/&lt;job id&gt; and sessions/&lt;worker id&gt;/&lt;session id&gt;.
 *     Absolute, because Docker mounts those folders into the containers.
 * @param dockerHost when not set, DOCKER_HOST or the current Docker context decides, as for the
 *     docker command
 * @param outputLimitBytes of stdout, and of stderr; the rest is dropped
 * @param pidsLimit processes and threads in a job, against fork bombs. A session has its own.
 * @param tmpfsMb the only place a job can write
 * @param sessions with the same open file and /tmp limits as jobs
 * @param egress how sessions reach the internet, when their environment lets them. Jobs never do.
 */
@ConfigurationProperties("gommage.sandbox")
public record SandboxProperties(
        Path jobsDir,
        String dockerHost,
        Map<String, Language> languages,
        @DefaultValue("1048576") int outputLimitBytes,
        @DefaultValue("64") int pidsLimit,
        @DefaultValue("64") int tmpfsMb,
        @DefaultValue("256") int openFilesLimit,
        @DefaultValue Sessions sessions,
        @DefaultValue Egress egress) {

    public SandboxProperties {
        if (jobsDir == null || !jobsDir.isAbsolute()) {
            throw new IllegalArgumentException(
                    "gommage.sandbox.jobs-dir must be an absolute path, but was: " + jobsDir);
        }
        languages = languages == null ? Map.of() : Map.copyOf(languages);
        egress = egress == null ? Egress.DISABLED : egress;
    }

    /**
     * @param image must already exist on the host
     * @param file such as main.py
     * @param command run with the job folder at /job, holding the code file and a file named stdin
     */
    public record Language(String image, String file, List<String> command) {
    }

    public record Sessions(Map<String, Environment> environments) {

        public Sessions {
            environments = environments == null ? Map.of() : Map.copyOf(environments);
        }
    }

    /**
     * @param image must already exist on the host, with sh, sleep and timeout, and GNU find, stat
     *     and cp for the file requests
     */
    public record Environment(String image, Map<String, ExecKind> execKinds) {

        public Environment {
            execKinds = execKinds == null ? Map.of() : Map.copyOf(execKinds);
        }
    }

    /**
     * A networked session gets a network of its own, with no route out, cut from subnetPool. Its
     * only way out is a proxy of its own, which also sits on the shared network named here.
     *
     * @param enabled off: every session that needs network access is refused
     * @param allowPublic off: only ALLOWLIST sessions, not PUBLIC ones
     * @param subnetPool must not overlap the LAN or a VPN
     * @param subnetPrefix the size of each session's subnet. A /28 holds 14 addresses.
     * @param deny addresses or CIDRs the proxies refuse, on top of the private ranges they always
     *     refuse, such as a server's own public IP
     * @param maxConnections open at once through one session's proxy
     */
    public record Egress(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("false") boolean allowPublic,
            @DefaultValue(DEFAULT_SUBNET_POOL) String subnetPool,
            @DefaultValue("28") int subnetPrefix,
            @DefaultValue("gommage-egress") String network,
            @DefaultValue("gommage-egress-proxy") String proxyImage,
            @DefaultValue("3128") int proxyPort,
            @DefaultValue("64") int proxyMemoryMb,
            @DefaultValue List<String> deny,
            @DefaultValue("32") int maxConnections) {

        static final String DEFAULT_SUBNET_POOL = "10.250.0.0/16";

        /** The defaults, for code that builds its properties by hand. */
        static final Egress DISABLED = new Egress(
                false, false, DEFAULT_SUBNET_POOL, 28, "gommage-egress", "gommage-egress-proxy", 3128, 64, List.of(), 32);

        public Egress {
            Ipv4Subnet pool;
            try {
                pool = Ipv4Subnet.parseOrNull(subnetPool);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("gommage.sandbox.egress.subnet-pool must start on a boundary of "
                        + "its size, as " + DEFAULT_SUBNET_POOL + " does, but was: " + subnetPool);
            }
            if (pool == null) {
                throw new IllegalArgumentException("gommage.sandbox.egress.subnet-pool must be an IPv4 CIDR such as "
                        + DEFAULT_SUBNET_POOL + ", but was: " + subnetPool);
            }
            if (subnetPrefix < 24 || subnetPrefix > 29 || subnetPrefix < pool.prefix()) {
                throw new IllegalArgumentException("gommage.sandbox.egress.subnet-prefix must be between 24 and 29, "
                        + "and no shorter than the pool's /" + pool.prefix() + ", but was: " + subnetPrefix);
            }
            if (network == null || network.isBlank() || proxyImage == null || proxyImage.isBlank()) {
                throw new IllegalArgumentException(
                        "gommage.sandbox.egress.network and gommage.sandbox.egress.proxy-image must not be blank");
            }
            if (proxyPort < 1024 || proxyPort > 65535) {
                throw new IllegalArgumentException(
                        "gommage.sandbox.egress.proxy-port must be between 1024 and 65535, but was: " + proxyPort);
            }
            if (proxyMemoryMb < 16) {
                throw new IllegalArgumentException(
                        "gommage.sandbox.egress.proxy-memory-mb must be at least 16, but was: " + proxyMemoryMb);
            }
            if (maxConnections < 1) {
                throw new IllegalArgumentException(
                        "gommage.sandbox.egress.max-connections must be at least 1, but was: " + maxConnections);
            }
            deny = deny == null ? List.of() : List.copyOf(deny);
            for (String entry : deny) {
                if (!isAddressOrCidr(entry)) {
                    throw new IllegalArgumentException(
                            "gommage.sandbox.egress.deny: '" + entry + "' is not an IP address or a CIDR");
                }
            }
        }

        /** The pool the session subnets are cut from. */
        Ipv4Subnet pool() {
            return Ipv4Subnet.parseOrNull(subnetPool);
        }

        /** IPv4 or IPv6, read as text only: a name is never looked up. */
        private static boolean isAddressOrCidr(String entry) {
            if (entry == null || entry.isBlank()) {
                return false;
            }
            int slash = entry.indexOf('/');
            String address = slash < 0 ? entry : entry.substring(0, slash);
            int maxPrefix = address.contains(":") ? 128 : 32;
            if (slash >= 0) {
                String prefix = entry.substring(slash + 1);
                if (!prefix.matches("[0-9]{1,3}") || Integer.parseInt(prefix) > maxPrefix) {
                    return false;
                }
            }
            if (maxPrefix == 32) {
                return Ipv4Subnet.parseAddress(address) != null;
            }
            try {
                InetAddress.ofLiteral(address);
                return true;
            } catch (IllegalArgumentException e) {
                return false;
            }
        }
    }

    /** @param command the code file is added as its last argument: [python] runs "python /exec/&lt;exec id&gt;.py" */
    public record ExecKind(String extension, List<String> command) {
    }
}
