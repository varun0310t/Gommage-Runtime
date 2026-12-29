package io.gommage.api.website;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * A person's browser with the website open in it. The browser keeps cookies and follows redirects,
 * and the website's pages send the CSRF cookie back in a header.
 */
final class Browser {

    static final String CSRF_COOKIE = "gommage-csrf";
    static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private final CookieManager cookies = new CookieManager();
    private final HttpClient http = HttpClient.newBuilder()
            .cookieHandler(cookies)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final String site;

    Browser(int port) {
        site = "http://localhost:" + port;
    }

    /** @param path where it ended up, after any redirects, with the part after the ? */
    record Answer(int status, String path, String body, HttpHeaders headers) {

        <T> T read(String jsonPath) {
            assertThat(status).as(body).isBetween(200, 299);
            return JsonPath.read(body, jsonPath);
        }

        String header(String name) {
            return headers.firstValue(name).orElseThrow();
        }
    }

    Answer signInWithGitHub() {
        return get("/oauth2/authorization/github");
    }

    Answer signInWith(String key) {
        return post("/website/sign-in", "application/x-www-form-urlencoded", "key=" + encoded(key));
    }

    /** The account that is signed in, or null. */
    String account() {
        Map<String, String> visitor = get("/website/visitor").read("$.visitor");
        return visitor == null ? null : visitor.get("accountName");
    }

    Answer get(String path) {
        return send(request(path).GET());
    }

    Answer post(String path, String contentType, String body) {
        return send(request(path)
                .header("Content-Type", contentType)
                .header(CSRF_HEADER, csrfToken())
                .POST(BodyPublishers.ofString(body)));
    }

    Answer post(String path) {
        return post(path, "application/json", "");
    }

    Answer makeKey(String name) {
        return post("/website/keys", "application/json", "{\"name\": \"" + name + "\"}");
    }

    Answer revokeKey(String name) {
        return post("/website/keys/" + encoded(name) + "/revoke");
    }

    Answer send(HttpRequest.Builder request) {
        try {
            HttpResponse<String> answer = http.send(request.build(), BodyHandlers.ofString());
            String path = answer.uri().toString().substring(site.length());
            return new Answer(answer.statusCode(), path, answer.body(), answer.headers());
        } catch (IOException e) {
            throw new AssertionError(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(site + path));
    }

    /** Which every answer sets that finds none. */
    private String csrfToken() {
        if (cookie(CSRF_COOKIE) == null) {
            get("/website/visitor");
        }
        return cookie(CSRF_COOKIE).getValue();
    }

    HttpCookie cookie(String name) {
        return cookies.getCookieStore().getCookies().stream()
                .filter(cookie -> cookie.getName().equals(name))
                .findFirst()
                .orElse(null);
    }

    private static String encoded(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
