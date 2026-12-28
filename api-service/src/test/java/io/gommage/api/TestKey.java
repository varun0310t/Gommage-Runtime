package io.gommage.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import io.gommage.api.auth.ApiKeys;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;

/**
 * The API lets nobody in without a key. MockMvc sends this one with every request, and a test that
 * sends requests over HTTP adds it itself.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestKey {

    public static final String ACCOUNT = "tests";
    public static final String NAME = "test";

    private final String key;

    TestKey(ApiKeys keys) {
        key = keys.create(ACCOUNT, NAME);
    }

    /** For the Authorization header. */
    public String bearer() {
        return "Bearer " + key;
    }

    @Bean
    MockMvcBuilderCustomizer everyMockMvcRequestHasTheKey() {
        return mvc -> mvc.defaultRequest(get("/").header(HttpHeaders.AUTHORIZATION, bearer()));
    }
}
