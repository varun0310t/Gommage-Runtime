package io.gommage.api.session;

import io.gommage.common.session.NetworkLevel;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;

/** One entry of the answer to GET /api/v1/sessions/environments. */
public record SessionEnvironment(
        String name, SortedSet<String> languages, NetworkLevel network, List<String> allowedHosts) {

    /** Sorted by name, as the languages are. */
    static List<SessionEnvironment> of(SessionProperties properties) {
        return properties.environments().entrySet().stream()
                .map(entry -> new SessionEnvironment(
                        entry.getKey(),
                        new TreeSet<>(entry.getValue().languages()),
                        entry.getValue().network(),
                        entry.getValue().allowedHosts()))
                .sorted((a, b) -> a.name().compareTo(b.name()))
                .toList();
    }
}
