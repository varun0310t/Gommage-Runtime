package io.gommage.api;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.gommage.common.session.WorkspaceFile;
import io.gommage.common.session.WorkspaceListing;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import tools.jackson.databind.json.JsonMapper;

/**
 * Answers a start with a container id, a delete with 204, and an exec with a SUCCEEDED result,
 * unless the test sets another answer. A test registers it in the workers table under its
 * {@link #url()}, and the API then places sessions on it.
 */
public final class FakeWorker implements AutoCloseable {

    public static final String CONTAINER = "fake-container";

    /** For its row. Like a real worker, it turns away whoever does not show it. */
    public static final String KEY = "key-of-the-fake-worker";

    /** The last change of every file it lists. */
    public static final Instant MODIFIED_AT = Instant.parse("2026-12-01T10:00:00Z");

    private static final String SUCCEEDED = """
            {"status": "SUCCEEDED", "failureReason": null, "exitCode": 0, "stdout": "", "stderr": "",
             "outputTruncated": false, "durationMs": 5}""";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpServer server;
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private boolean stopped;

    public volatile Answer startAnswer = new Answer(201, "{\"containerId\": \"" + CONTAINER + "\"}");

    public volatile Answer execAnswer = new Answer(200, SUCCEEDED);

    /** When set, what every request for files is answered with instead. */
    public volatile Answer fileAnswer;

    /** By path. A test may add some; uploads land here. */
    public final Map<String, byte[]> files = new ConcurrentHashMap<>();

    public FakeWorker() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", this::answer);
        server.setExecutor(threads);
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Oldest first. */
    public List<Received> received() {
        return received;
    }

    private void answer(HttpExchange exchange) throws IOException {
        try {
            if (!("Bearer " + KEY).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                send(exchange, new Answer(401, null));
                return;
            }
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            byte[] body = exchange.getRequestBody().readAllBytes();
            received.add(new Received(method, path, new String(body, StandardCharsets.UTF_8)));
            int files = path.indexOf("/files");
            if (files >= 0) {
                answerFile(exchange, method, path.substring(files + "/files".length()), body);
                return;
            }
            send(exchange, switch (method) {
                case "DELETE" -> new Answer(204, null);
                case "POST" -> path.endsWith("/exec") ? execAnswer : startAnswer;
                default -> new Answer(405, null);
            });
        } finally {
            exchange.close();
        }
    }

    /** @param file empty for the listing, otherwise a slash and the file's path */
    private void answerFile(HttpExchange exchange, String method, String file, byte[] body) throws IOException {
        if (fileAnswer != null) {
            send(exchange, fileAnswer);
            return;
        }
        if (file.isEmpty()) {
            List<WorkspaceFile> listing = files.entrySet().stream()
                    .map(entry -> new WorkspaceFile(
                            entry.getKey(), WorkspaceFile.Type.FILE, entry.getValue().length, MODIFIED_AT))
                    .sorted(Comparator.comparing(WorkspaceFile::path))
                    .toList();
            send(exchange, 200, "application/json", JSON.writeValueAsBytes(new WorkspaceListing(listing, false)));
            return;
        }
        String path = file.substring(1);
        if (method.equals("PUT")) {
            files.put(path, body);
            WorkspaceFile stored = new WorkspaceFile(path, WorkspaceFile.Type.FILE, body.length, MODIFIED_AT);
            send(exchange, 201, "application/json", JSON.writeValueAsBytes(stored));
            return;
        }
        byte[] content = files.get(path);
        if (content == null) {
            send(exchange, new Answer(404, "{\"status\": 404, \"detail\": \"There is no file " + path
                    + " in /workspace\", \"path\": \"" + path + "\"}"));
            return;
        }
        send(exchange, 200, "application/octet-stream", content);
    }

    private static void send(HttpExchange exchange, Answer answer) throws IOException {
        if (answer.body() == null) {
            exchange.sendResponseHeaders(answer.status(), -1);
            return;
        }
        String contentType = answer.status() < 300 ? "application/json" : "application/problem+json";
        send(exchange, answer.status(), contentType, answer.body().getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange exchange, int status, String contentType, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        // 0 would mean a body of any length, sent in chunks; -1 means none.
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        exchange.getResponseBody().write(body);
    }

    /** From then on, a worker that cannot be reached. */
    @Override
    public synchronized void close() {
        if (!stopped) {
            stopped = true;
            server.stop(0);
            threads.close();
        }
    }

    public record Received(String method, String path, String body) {
    }

    /** A null body is an empty answer. */
    public record Answer(int status, String body) {
    }
}
