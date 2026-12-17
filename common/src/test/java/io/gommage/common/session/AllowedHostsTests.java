package io.gommage.common.session;

import static io.gommage.common.session.NetworkLevel.ALLOWLIST;
import static io.gommage.common.session.NetworkLevel.OFF;
import static io.gommage.common.session.NetworkLevel.PUBLIC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AllowedHostsTests {

    @Test
    void namesAndWildcardsAreKeptInOrderInLowerCase() {
        assertEquals(
                List.of("pypi.org", "files.pythonhosted.org", "*.githubusercontent.com"),
                AllowedHosts.checked(ALLOWLIST, List.of("PyPI.org", "files.pythonhosted.org", "*.githubusercontent.com")));
    }

    @Test
    void offAndPublicTakeNoHosts() {
        assertEquals(List.of(), AllowedHosts.checked(OFF, null));
        assertEquals(List.of(), AllowedHosts.checked(null, List.of()));
        assertEquals(List.of(), AllowedHosts.checked(PUBLIC, List.of()));
        assertRefused(
                "allowed hosts are only for an ALLOWLIST network, not OFF",
                () -> AllowedHosts.checked(OFF, List.of("pypi.org")));
        assertRefused(
                "allowed hosts are only for an ALLOWLIST network, not PUBLIC",
                () -> AllowedHosts.checked(PUBLIC, List.of("pypi.org")));
    }

    @Test
    void anAllowlistWithNoHostsIsRefusedRatherThanAllowingEverything() {
        assertRefused(
                "an ALLOWLIST network needs at least one allowed host",
                () -> AllowedHosts.checked(ALLOWLIST, List.of()));
        assertRefused(
                "an ALLOWLIST network needs at least one allowed host",
                () -> AllowedHosts.checked(ALLOWLIST, null));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
        "*                       | '*' would allow every host. Use the PUBLIC network for that",
        "https://pypi.org        | 'https://pypi.org' must be a bare hostname such as pypi.org, without a scheme, port or path",
        "pypi.org:443            | 'pypi.org:443' must be a bare hostname such as pypi.org, without a scheme, port or path",
        "pypi.org/simple         | 'pypi.org/simple' must be a bare hostname such as pypi.org, without a scheme, port or path",
        "10.0.0.1                | '10.0.0.1' is an IP address. Allowed hosts are hostnames",
        "::1                     | '::1' must be a bare hostname such as pypi.org, without a scheme, port or path",
        "*.com                   | '*.com' must name a domain of at least two labels after '*.', as in *.example.com",
        "api*.example.com        | 'api*.example.com' may only have a wildcard as its first label, as in *.example.com",
        "a.*.example.com         | 'a.*.example.com' may only have a wildcard as its first label, as in *.example.com",
        "localhost               | 'localhost' is not a hostname such as pypi.org",
        "pypi..org               | 'pypi..org' is not a hostname such as pypi.org",
        "-pypi.org               | '-pypi.org' is not a hostname such as pypi.org",
        "pypi_org.com            | 'pypi_org.com' is not a hostname such as pypi.org",
        "\"pypi.org \"            | 'pypi.org ' is not a hostname such as pypi.org",
    })
    void aHostThatBreaksARuleIsRefusedWithTheRule(String host, String message) {
        assertRefused(message, () -> AllowedHosts.checked(ALLOWLIST, List.of(host)));
    }

    @Test
    void aBlankHostIsRefused() {
        assertRefused(
                "an allowed host must not be blank",
                () -> AllowedHosts.checked(ALLOWLIST, Collections.singletonList(null)));
        assertRefused("an allowed host must not be blank", () -> AllowedHosts.checked(ALLOWLIST, List.of(" ")));
    }

    @Test
    void aLabelOfMoreThan63CharactersIsRefused() {
        String longest = "a".repeat(63) + ".com";
        assertEquals(List.of(longest), AllowedHosts.checked(ALLOWLIST, List.of(longest)));
        assertTrue(refusal(() -> AllowedHosts.checked(ALLOWLIST, List.of("a" + longest)))
                .endsWith("is not a hostname such as pypi.org"));
    }

    @Test
    void aHostListedTwiceIsRefusedWhateverItsCase() {
        assertRefused(
                "'pypi.org' is listed twice",
                () -> AllowedHosts.checked(ALLOWLIST, List.of("pypi.org", "PYPI.org")));
    }

    @Test
    void aHostInsideAWildcardOfTheListIsRefused() {
        assertRefused(
                "'pypi.org' is already covered by '*.pypi.org'",
                () -> AllowedHosts.checked(ALLOWLIST, List.of("pypi.org", "*.pypi.org")));
        assertRefused(
                "'files.pypi.org' is already covered by '*.pypi.org'",
                () -> AllowedHosts.checked(ALLOWLIST, List.of("*.pypi.org", "files.pypi.org")));
        assertRefused(
                "'*.a.example.com' is already covered by '*.example.com'",
                () -> AllowedHosts.checked(ALLOWLIST, List.of("*.a.example.com", "*.example.com")));
        // Only a whole label counts: notpypi.org is another domain.
        assertEquals(2, AllowedHosts.checked(ALLOWLIST, List.of("*.pypi.org", "notpypi.org")).size());
    }

    @Test
    void atMost64HostsAreTaken() {
        List<String> hosts = new ArrayList<>(IntStream.range(0, 64).mapToObj(i -> "h" + i + ".example.com").toList());
        assertEquals(64, AllowedHosts.checked(ALLOWLIST, hosts).size());
        hosts.add("one-more.example.com");
        assertRefused("at most 64 allowed hosts, but there are 65", () -> AllowedHosts.checked(ALLOWLIST, hosts));
    }

    @Test
    void eachLevelLeadsToTheWorkerLevelsThatCanServeIt() {
        assertEquals(List.of(OFF, ALLOWLIST, PUBLIC), OFF.orWider());
        assertEquals(List.of(ALLOWLIST, PUBLIC), ALLOWLIST.orWider());
        assertEquals(List.of(PUBLIC), PUBLIC.orWider());
    }

    private static void assertRefused(String message, Executable check) {
        assertEquals(message, assertThrows(IllegalArgumentException.class, check).getMessage());
    }

    private static String refusal(Executable check) {
        return assertThrows(IllegalArgumentException.class, check).getMessage();
    }
}
