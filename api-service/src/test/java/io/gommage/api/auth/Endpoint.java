package io.gommage.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** One of the REST API's, as Spring itself knows them, so a test also covers those added later. */
record Endpoint(String method, String pattern) {

    static List<Endpoint> all(RequestMappingHandlerMapping mappings) {
        return mappings.getHandlerMethods().keySet().stream()
                .flatMap(mapping -> of(mapping).stream())
                .toList();
    }

    private static List<Endpoint> of(RequestMappingInfo mapping) {
        List<String> methods = mapping.getMethodsCondition().getMethods().stream().map(Enum::name).toList();
        return mapping.getPathPatternsCondition().getPatternValues().stream()
                .flatMap(pattern -> (methods.isEmpty() ? List.of("GET") : methods)
                        .stream().map(method -> new Endpoint(method, pattern)))
                .toList();
    }

    boolean takesAnId() {
        return pattern.contains("{id}");
    }

    String path(String id) {
        String path = pattern.replace("{id}", id).replace("{*path}", "a.txt");
        assertThat(path).as("a variable that this does not fill in yet").doesNotContain("{");
        return path;
    }
}
