package io.gommage.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import io.gommage.api.auth.ApiKeys;
import io.gommage.api.auth.Caller;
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
    private final Caller caller;

    TestKey(ApiKeys keys) {
        key = keys.create(ACCOUNT, NAME);
        caller = keys.callerOf(key).orElseThrow();
    }

    /** For the Authorization header. */
    public String bearer() {
        return "Bearer " + key;
    }

    /** For a test that saves a job or session itself: these requests only see what is their account's. */
    public Caller caller() {
        return caller;
    }

    @Bean
    MockMvcBuilderCustomizer everyMockMvcRequestHasTheKey() {
        return mvc -> mvc.defaultRequest(get("/").header(HttpHeaders.AUTHORIZATION, bearer()));
    }
}
