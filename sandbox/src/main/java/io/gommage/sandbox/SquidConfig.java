package io.gommage.sandbox;

import io.gommage.common.session.NetworkLevel;
import java.util.ArrayList;
import java.util.List;

/** The squid.conf of one session's proxy. */
final class SquidConfig {

    /**
     * Private, loopback, link-local (cloud metadata among them), CGNAT, benchmarking, multicast and
     * reserved ranges. Squid holds IPv4 addresses in their IPv6-mapped form, so ::ffff:0:0/96 must
     * not be listed: Squid would read it as all of IPv4.
     */
    static final List<String> ALWAYS_BLOCKED = List.of(
            "0.0.0.0/8",
            "10.0.0.0/8",
            "100.64.0.0/10",
            "127.0.0.0/8",
            "169.254.0.0/16",
            "172.16.0.0/12",
            "192.0.0.0/24",
            "192.168.0.0/16",
            "198.18.0.0/15",
            "224.0.0.0/4",
            "240.0.0.0/4",
            "::1/128",
            "64:ff9b::/96",
            "2001::/32",
            "2002::/16",
            "fc00::/7",
            "fe80::/10",
            "ff00::/8");

    private SquidConfig() {
    }

    /**
     * Order matters. An unlisted name is refused by dstdomain, which needs no DNS lookup, before
     * "blocked" looks it up, so a secret cannot leave inside a DNS name. "blocked" refuses a name if
     * any of its addresses is in a blocked range.
     *
     * @param level ALLOWLIST or PUBLIC
     * @param hosts already checked by {@link io.gommage.common.session.AllowedHosts}
     * @param listenIp the proxy's address on the session network only
     * @param extraDeny addresses or CIDRs, already checked
     * @param maxConnections open at once from the sandbox, the proxy's only client
     */
    static String render(
            NetworkLevel level,
            List<String> hosts,
            String listenIp,
            int port,
            List<String> extraDeny,
            int maxConnections) {
        if (level == NetworkLevel.OFF) {
            throw new IllegalArgumentException("A session without network access has no proxy");
        }
        List<String> blocked = new ArrayList<>(ALWAYS_BLOCKED);
        blocked.addAll(extraDeny);
        StringBuilder conf = new StringBuilder();
        conf.append("http_port ").append(listenIp).append(':').append(port).append('\n');
        // The sandbox is the proxy's only client, so this caps the whole session. Squid refuses a
        // connection only once more than this many are open already, so it lets one more through.
        conf.append("client_ip_max_connections ").append(maxConnections - 1).append('\n');
        conf.append("""
                pid_filename none
                cache deny all
                cache_mem 0 MB
                via off
                forwarded_for delete
                httpd_suppress_version_string on
                shutdown_lifetime 1 seconds
                coredump_dir /tmp
                logformat gommage %ts.%03tu %>a %Ss/%>Hs %rm %ru %<a
                access_log stdio:/dev/stdout gommage
                cache_log /dev/stderr

                acl Safe_ports port 80 443
                acl SSL_ports port 443
                """);
        conf.append("acl blocked dst ").append(String.join(" ", blocked)).append('\n');
        if (level == NetworkLevel.ALLOWLIST) {
            conf.append("acl allowed dstdomain -n ").append(String.join(" ", squidDomains(hosts))).append('\n');
        }
        conf.append("""

                http_access deny !Safe_ports
                http_access deny CONNECT !SSL_ports
                """);
        if (level == NetworkLevel.ALLOWLIST) {
            conf.append("http_access deny !allowed\n");
        }
        conf.append("""
                http_access deny blocked
                http_access allow all
                """);
        return conf.toString();
    }

    /** *.example.com is Squid's .example.com, which also matches example.com itself. */
    private static List<String> squidDomains(List<String> hosts) {
        if (hosts.isEmpty()) {
            throw new IllegalArgumentException("An ALLOWLIST proxy needs at least one host");
        }
        return hosts.stream().map(host -> host.startsWith("*.") ? host.substring(1) : host).toList();
    }
}
