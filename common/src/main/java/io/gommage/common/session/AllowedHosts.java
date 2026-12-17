package io.gommage.common.session;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The hosts an ALLOWLIST session may reach: names such as pypi.org, or *.example.com for the
 * domain and all its subdomains. The API checks them in its config, and the worker again.
 */
public final class AllowedHosts {

    public static final int MAX_HOSTS = 64;

    private static final int MAX_NAME_LENGTH = 253;

    private static final Pattern LABEL = Pattern.compile("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?");

    private static final Pattern DIGITS = Pattern.compile("[0-9]+");

    private AllowedHosts() {
    }

    /**
     * @param level null counts as OFF
     * @param hosts null counts as none
     * @return the hosts in lower case, in the order given
     * @throws IllegalArgumentException naming the first host that breaks a rule
     */
    public static List<String> checked(NetworkLevel level, List<String> hosts) {
        NetworkLevel network = level == null ? NetworkLevel.OFF : level;
        List<String> given = hosts == null ? List.of() : hosts;
        if (network != NetworkLevel.ALLOWLIST) {
            if (!given.isEmpty()) {
                throw new IllegalArgumentException("allowed hosts are only for an ALLOWLIST network, not " + network);
            }
            return List.of();
        }
        // An empty list must never mean "everything".
        if (given.isEmpty()) {
            throw new IllegalArgumentException("an ALLOWLIST network needs at least one allowed host");
        }
        if (given.size() > MAX_HOSTS) {
            throw new IllegalArgumentException(
                    "at most " + MAX_HOSTS + " allowed hosts, but there are " + given.size());
        }
        List<String> checked = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String host : given) {
            String name = checked(host);
            if (!seen.add(name)) {
                throw new IllegalArgumentException("'" + name + "' is listed twice");
            }
            checked.add(name);
        }
        refuseCovered(checked);
        return List.copyOf(checked);
    }

    private static String checked(String host) {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("an allowed host must not be blank");
        }
        String name = host.toLowerCase(Locale.ROOT);
        if (name.equals("*")) {
            throw new IllegalArgumentException("'*' would allow every host. Use the PUBLIC network for that");
        }
        if (name.contains(":") || name.contains("/")) {
            throw new IllegalArgumentException("'" + host + "' must be a bare hostname such as pypi.org, "
                    + "without a scheme, port or path");
        }
        boolean wildcard = name.startsWith("*.");
        String domain = wildcard ? name.substring(2) : name;
        if (domain.contains("*")) {
            throw new IllegalArgumentException(
                    "'" + host + "' may only have a wildcard as its first label, as in *.example.com");
        }
        String[] labels = domain.split("\\.", -1);
        if (DIGITS.matcher(labels[labels.length - 1]).matches()) {
            throw new IllegalArgumentException("'" + host + "' is an IP address. Allowed hosts are hostnames");
        }
        if (wildcard && labels.length < 2) {
            throw new IllegalArgumentException("'" + host + "' must name a domain of at least two labels after "
                    + "'*.', as in *.example.com");
        }
        if (labels.length < 2 || domain.length() > MAX_NAME_LENGTH || !allValid(labels)) {
            throw new IllegalArgumentException("'" + host + "' is not a hostname such as pypi.org");
        }
        return name;
    }

    private static boolean allValid(String[] labels) {
        for (String label : labels) {
            if (!LABEL.matcher(label).matches()) {
                return false;
            }
        }
        return true;
    }

    /** The proxy refuses a list where one entry is inside another's wildcard. */
    private static void refuseCovered(List<String> hosts) {
        for (String wildcard : hosts) {
            if (!wildcard.startsWith("*.")) {
                continue;
            }
            String domain = wildcard.substring(2);
            for (String host : hosts) {
                String name = host.startsWith("*.") ? host.substring(2) : host;
                if (!host.equals(wildcard) && (name.equals(domain) || name.endsWith("." + domain))) {
                    throw new IllegalArgumentException("'" + host + "' is already covered by '" + wildcard + "'");
                }
            }
        }
    }
}
