package io.gommage.common.session;

/**
 * A worker's answer once a session's container is running. The API then marks the session ACTIVE
 * with this container id.
 */
public record StartSessionResponse(String containerId) {
}
