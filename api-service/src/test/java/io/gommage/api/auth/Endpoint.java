package io.gommage.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.function.Predicate;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** As Spring itself knows them, so a test also covers those added later. */
public record Endpoint(String method, String pattern) {

    /** Everything but the website's: the REST API's, and any that a library adds. */
    public static List<Endpoint> ofTheApi(RequestMappingHandlerMapping mappings) {
        return of(mappings, method -> !isOfTheWebsite(method));
    }

    public static List<Endpoint> ofTheWebsite(RequestMappingHandlerMapping mappings) {
        return of(mappings, Endpoint::isOfTheWebsite);
    }

    private static boolean isOfTheWebsite(HandlerMethod method) {
        return method.getBeanType().getPackageName().equals("io.gommage.api.website");
    }

    private static List<Endpoint> of(RequestMappingHandlerMapping mappings, Predicate<HandlerMethod> wanted) {
        return mappings.getHandlerMethods().entrySet().stream()
                .filter(entry -> wanted.test(entry.getValue()))
                .flatMap(entry -> of(entry.getKey()).stream())
                .toList();
    }

    private static List<Endpoint> of(RequestMappingInfo mapping) {
        List<String> methods = mapping.getMethodsCondition().getMethods().stream().map(Enum::name).toList();
        return mapping.getPathPatternsCondition().getPatternValues().stream()
                .flatMap(pattern -> (methods.isEmpty() ? List.of("GET") : methods)
                        .stream().map(method -> new Endpoint(method, pattern)))
                .toList();
    }

    public boolean takesAnId() {
        return pattern.contains("{id}");
    }

    public String path(String id) {
        String path = pattern.replace("{id}", id).replace("{*path}", "a.txt").replace("{name}", "a-name");
        assertThat(path).as("a variable that this does not fill in yet").doesNotContain("{");
        return path;
    }
}
