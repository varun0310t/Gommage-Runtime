package io.gommage.api.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.gommage.api.TestcontainersConfiguration;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.InitializeResult;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * The MCP endpoint, reached the way an agent reaches it: with the MCP Java SDK's own client, over
 * HTTP, against the API on a random port. Real PostgreSQL and Kafka, as for the other API tests.
 */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = "gommage.mcp.allowed-origins=http://allowed.example")
@Import(TestcontainersConfiguration.class)
class McpEndpointTests {

    private static final String TOOLS_LIST = "{\"jsonrpc\": \"2.0\", \"id\": 1, \"method\": \"tools/list\", \"params\": {}}";

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Test
    void anAgentConnectsAndLearnsWhatTheServerIs() {
        try (McpSyncClient client = client()) {
            InitializeResult server = client.initialize();

            assertThat(server.serverInfo().name()).isEqualTo("gommage");
            assertThat(server.serverInfo().version()).isEqualTo("0.1.0");
            assertThat(server.instructions())
                    .contains("isolated sandboxes")
                    // The limits are filled in from the gommage.jobs settings.
                    .contains("up to 60 seconds and 1024 MB")
                    .contains("uploads one of up to 64 MB")
                    .doesNotContain("${");
        }
    }

    @Test
    void aPlainJsonRpcCallNeedsNoHandshakeFirst() throws Exception {
        HttpResponse<String> response = postToMcp(TOOLS_LIST, null);

        assertThat(response.statusCode()).isEqualTo(200);
        List<String> tools = JsonPath.read(response.body(), "$.result.tools[*].name");
        assertThat(tools).contains("run_code", "get_job");
    }

    @Test
    void aRequestFromAWebPageIsTurnedAway() throws Exception {
        HttpResponse<String> response = postToMcp(TOOLS_LIST, "http://evil.example");

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat((String) JsonPath.read(response.body(), "$.jsonrpc")).isEqualTo("2.0");
        assertThat((String) JsonPath.read(response.body(), "$.error.message")).contains("origin");
    }

    @Test
    void aRequestFromAnAllowedOriginGetsThrough() throws Exception {
        assertThat(postToMcp(TOOLS_LIST, "http://allowed.example").statusCode()).isEqualTo(200);
    }

    @Test
    void theOriginCheckLeavesTheRestApiAlone() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri("/api/v1/jobs"))
                .header("Origin", "http://evil.example")
                .build();

        assertThat(http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
    }

    // ---- helpers ----------------------------------------------------------------------------

    private McpSyncClient client() {
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                .endpoint("/mcp")
                .build();
        return McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build();
    }

    /** A JSON-RPC request as curl or Postman would send it, with no MCP client in between. */
    private HttpResponse<String> postToMcp(String body, String origin) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri("/mcp"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (origin != null) {
            request.header("Origin", origin);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
