package io.gommage.api.session;

import java.util.List;

/** The answer to GET /api/v1/sessions/sizes. */
public record SessionSizes(String defaultSize, List<Size> sizes) {

    public record Size(String name, int cpuMillicores, int memoryMb, int workspaceMb, int processes) {
    }

    static SessionSizes of(SessionProperties properties) {
        return new SessionSizes(
                properties.defaultSize(),
                properties.sizes().entrySet().stream()
                        .map(entry -> new Size(
                                entry.getKey(),
                                entry.getValue().cpuMillicores(),
                                entry.getValue().memoryMb(),
                                entry.getValue().workspaceMb(),
                                entry.getValue().processes()))
                        .toList());
    }
}
