package io.gommage.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.gommage.common.session.NetworkLevel;
import java.util.List;
import org.junit.jupiter.api.Test;

class SquidConfigTests {

    @Test
    void anAllowlistProxyListensOnlyOnTheSessionNetworkAndAllowsOnlyItsHosts() {
        String conf = SquidConfig.render(
                NetworkLevel.ALLOWLIST, List.of("pypi.org", "*.pythonhosted.org"), "10.250.0.18", 3128, List.of(), 32);

        // One less: Squid lets one more through than it says.
        assertThat(conf).startsWith("http_port 10.250.0.18:3128\nclient_ip_max_connections 31\n");
        assertThat(conf).contains("\nacl allowed dstdomain -n pypi.org .pythonhosted.org\n");
        assertThat(accessRules(conf)).containsExactly(
                "http_access deny !Safe_ports",
                "http_access deny CONNECT !SSL_ports",
                "http_access deny !allowed",
                "http_access deny blocked",
                "http_access allow all");
    }

    @Test
    void aPublicProxyHasNoAllowedHostsButStillRefusesTheBlockedRanges() {
        String conf = SquidConfig.render(NetworkLevel.PUBLIC, List.of(), "10.250.0.18", 3128, List.of(), 32);

        assertThat(conf).doesNotContain("allowed");
        assertThat(accessRules(conf)).containsExactly(
                "http_access deny !Safe_ports",
                "http_access deny CONNECT !SSL_ports",
                "http_access deny blocked",
                "http_access allow all");
    }

    @Test
    void theBlockedRangesCoverTheHostMetadataAndPrivateNetworks() {
        String conf = SquidConfig.render(NetworkLevel.PUBLIC, List.of(), "10.250.0.18", 3128, List.of(), 32);

        assertThat(blocked(conf)).contains(
                "10.0.0.0/8", "127.0.0.0/8", "169.254.0.0/16", "172.16.0.0/12", "192.168.0.0/16", "::1/128", "fc00::/7");
        // Squid would read it as all of IPv4.
        assertThat(blocked(conf)).doesNotContain("::ffff:0:0/96");
    }

    @Test
    void theConfiguredDenyEntriesAreBlockedToo() {
        String conf = SquidConfig.render(
                NetworkLevel.PUBLIC, List.of(), "10.250.0.18", 3128, List.of("203.0.113.7", "2001:db8::/32"), 32);

        assertThat(blocked(conf)).endsWith("203.0.113.7", "2001:db8::/32");
    }

    @Test
    void onlyPortsEightyAndFourFortyThreeAreReachable() {
        String conf = SquidConfig.render(NetworkLevel.PUBLIC, List.of(), "10.250.0.18", 3128, List.of(), 32);

        assertThat(conf).contains("\nacl Safe_ports port 80 443\n", "\nacl SSL_ports port 443\n");
    }

    @Test
    void nothingIsCachedOrToldAboutTheClient() {
        String conf = SquidConfig.render(NetworkLevel.PUBLIC, List.of(), "10.250.0.18", 3128, List.of(), 32);

        assertThat(conf).contains("\ncache deny all\n", "\nforwarded_for delete\n", "\nvia off\n");
    }

    @Test
    void thereIsNoProxyWithoutANetworkOrAnAllowlistWithoutHosts() {
        assertThatThrownBy(() -> SquidConfig.render(NetworkLevel.OFF, List.of(), "10.250.0.18", 3128, List.of(), 32))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SquidConfig.render(NetworkLevel.ALLOWLIST, List.of(), "10.250.0.18", 3128, List.of(), 32))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static List<String> accessRules(String conf) {
        return conf.lines().filter(line -> line.startsWith("http_access")).toList();
    }

    private static List<String> blocked(String conf) {
        String line = conf.lines().filter(l -> l.startsWith("acl blocked dst ")).findFirst().orElseThrow();
        return List.of(line.substring("acl blocked dst ".length()).split(" "));
    }
}
