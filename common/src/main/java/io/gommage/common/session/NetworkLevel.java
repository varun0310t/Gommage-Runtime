package io.gommage.common.session;

import java.util.Arrays;
import java.util.List;

/** What a session's code may reach. Each level gives everything the one before it gives, and more. */
public enum NetworkLevel {
    /** Nothing: the sandbox has no network at all. */
    OFF,
    /** Only the session's allowed hosts, on ports 80 and 443. */
    ALLOWLIST,
    /** Any public host on ports 80 and 443. Private addresses are still refused. */
    PUBLIC;

    /** The levels a worker may give and still serve a session of this one, such as [ALLOWLIST, PUBLIC]. */
    public List<NetworkLevel> orWider() {
        return Arrays.stream(values()).filter(level -> level.compareTo(this) >= 0).toList();
    }
}
