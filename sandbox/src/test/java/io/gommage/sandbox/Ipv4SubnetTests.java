package io.gommage.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class Ipv4SubnetTests {

    @Test
    void aPoolIsCutIntoSubnetsOneAfterAnother() {
        Ipv4Subnet pool = Ipv4Subnet.parseOrNull("10.250.0.0/16");

        assertThat(pool.parts(28)).isEqualTo(4096);
        assertThat(pool.part(0, 28)).hasToString("10.250.0.0/28");
        assertThat(pool.part(1, 28)).hasToString("10.250.0.16/28");
        assertThat(pool.part(4095, 28)).hasToString("10.250.255.240/28");
    }

    @Test
    void theProxyGetsTheSubnetsSecondAddress() {
        assertThat(Ipv4Subnet.parseOrNull("10.250.0.16/28").address(2)).isEqualTo("10.250.0.18");
    }

    @Test
    void theTopOfTheAddressSpaceDoesNotOverflow() {
        Ipv4Subnet top = Ipv4Subnet.parseOrNull("255.255.255.240/28");

        assertThat(top.address(15)).isEqualTo("255.255.255.255");
        assertThat(top.overlaps(Ipv4Subnet.parseOrNull("255.255.255.0/24"))).isTrue();
    }

    @Test
    void subnetsOverlapWhenOneHoldsAnyAddressOfTheOther() {
        Ipv4Subnet subnet = Ipv4Subnet.parseOrNull("10.250.0.16/28");

        assertThat(subnet.overlaps(Ipv4Subnet.parseOrNull("10.250.0.0/16"))).isTrue();
        assertThat(subnet.overlaps(Ipv4Subnet.parseOrNull("10.250.0.16/28"))).isTrue();
        assertThat(subnet.overlaps(Ipv4Subnet.parseOrNull("10.250.0.0/28"))).isFalse();
        assertThat(subnet.overlaps(Ipv4Subnet.parseOrNull("10.250.0.32/28"))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.250.0.0", "fd00::/64", "10.250.0/16", "256.0.0.0/8", "10.250.0.0/33", "a.b.c.d/8", ""})
    void whatIsNotAnIpv4SubnetIsNull(String text) {
        assertThat(Ipv4Subnet.parseOrNull(text)).isNull();
    }

    @Test
    void anAddressPastItsPrefixIsRefused() {
        assertThatThrownBy(() -> Ipv4Subnet.parseOrNull("10.250.0.1/16"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("10.250.0.1/16");
    }
}
