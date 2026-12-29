package io.gommage.api.website;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import org.springframework.web.util.UriComponentsBuilder;

/** The three addresses of GitHub that a sign-in uses. A test says who is sitting at the browser. */
final class FakeGitHub implements AutoCloseable {

    static final String CLIENT_ID = "the-id";
    static final String CLIENT_SECRET = "the-secret";

    private record Person(long id, String name) {
    }

    /** @param challenge what the code must be exchanged with, so that a stolen code is worth nothing */
    private record Grant(Person person, String challenge) {
    }

    private final HttpServer server;
    private final Map<String, Grant> grants = new ConcurrentHashMap<>();
    private final Map<String, Person> tokens = new ConcurrentHashMap<>();

    /** Null for someone who clicks Cancel. */
    private volatile Person person;

    private volatile Map<String, String> lastAsked;

    FakeGitHub() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/login/oauth/authorize", this::authorize);
        server.createContext("/login/oauth/access_token", this::exchange);
        server.createContext("/user", this::user);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void isUsedBy(long id, String name) {
        person = new Person(id, name);
    }

    void isCancelled() {
        person = null;
    }

    /** What the website sent the last person here with. */
    Map<String, String> lastAsked() {
        return lastAsked;
    }

    /** Sends the browser back with a code, as GitHub does after a click on Authorize. */
    private void authorize(HttpExchange exchange) throws IOException {
        Map<String, String> asked = parameters(exchange.getRequestURI().getRawQuery());
        lastAsked = asked;
        UriComponentsBuilder back = UriComponentsBuilder.fromUriString(asked.get("redirect_uri"))
                .queryParam("state", "{state}");
        if (person == null) {
            back.queryParam("error", "access_denied");
        } else {
            String code = UUID.randomUUID().toString();
            grants.put(code, new Grant(person, asked.get("code_challenge")));
            back.queryParam("code", code);
        }
        exchange.getResponseHeaders().add("Location", back.encode().buildAndExpand(asked.get("state")).toUriString());
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
    }

    private void exchange(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> sent = parameters(body);
        Grant grant = grants.remove(sent.get("code"));
        String login = Base64.getEncoder()
                .encodeToString((CLIENT_ID + ":" + CLIENT_SECRET).getBytes(StandardCharsets.UTF_8));
        if (grant == null
                || !("Basic " + login).equals(exchange.getRequestHeaders().getFirst("Authorization"))
                || !challenge(sent.get("code_verifier")).equals(grant.challenge())) {
            send(exchange, 400, "{\"error\": \"bad_verification_code\"}");
            return;
        }
        String token = "gho_" + UUID.randomUUID();
        tokens.put(token, grant.person());
        send(exchange, 200, """
                {"access_token": "%s", "expires_in": 28800, "refresh_token": "ghr_1",
                 "refresh_token_expires_in": 15897600, "scope": "", "token_type": "bearer"}""".formatted(token));
    }

    private void user(HttpExchange exchange) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("Authorization").substring("Bearer ".length());
        Person who = tokens.get(token);
        send(exchange, 200, """
                {"login": "%s", "id": %d, "type": "User", "name": null, "email": null}"""
                .formatted(who.name(), who.id()));
    }

    private static Map<String, String> parameters(String query) {
        return UriComponentsBuilder.newInstance().query(query).build().getQueryParams().toSingleValueMap()
                .entrySet().stream()
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        entry -> URLDecoder.decode(entry.getValue(), StandardCharsets.UTF_8)));
    }

    private static String challenge(String verifier) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void send(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
