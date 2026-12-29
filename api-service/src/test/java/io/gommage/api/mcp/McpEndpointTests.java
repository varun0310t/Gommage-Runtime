package io.gommage.api.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.gommage.api.TestKey;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/** With the MCP Java SDK's own client, over HTTP, as an agent would. */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            "gommage.mcp.allowed-origins=http://allowed.example",
            "gommage.sessions.environments.python-pip.languages=python,shell",
            "gommage.sessions.environments.python-pip.network=allowlist",
            "gommage.sessions.environments.python-pip.allowed-hosts=pypi.org,files.pythonhosted.org",
            "gommage.sessions.environments.web.languages=python",
            "gommage.sessions.environments.web.network=public",
        })
@Import(TestcontainersConfiguration.class)
class McpEndpointTests {

    private static final String TOOLS_LIST = "{\"jsonrpc\": \"2.0\", \"id\": 1, \"method\": \"tools/list\", \"params\": {}}";

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private TestKey testKey;

    @Test
    void anAgentConnectsAndLearnsWhatTheServerIs() {
        try (McpSyncClient client = client()) {
            InitializeResult server = client.initialize();

            assertThat(server.serverInfo().name()).isEqualTo("gommage");
            assertThat(server.serverInfo().version()).isEqualTo("0.1.0");
            assertThat(server.instructions())
                    .contains("isolated sandboxes")
                    // The limits are filled in from the gommage.jobs and gommage.sessions settings.
                    .contains("up to 60 seconds and 1024 MB")
                    // The sizes are filled in from gommage.sessions.sizes, in their order.
                    .contains("The sizes are small (0.5 CPU, 512 MB of memory, 256 MB of /workspace, 64 processes), "
                            + "medium (1 CPU, 1024 MB of memory, 512 MB of /workspace, 128 processes), "
                            + "large (2 CPU, 2048 MB of memory, 1024 MB of /workspace, 256 processes).")
                    .contains("starts a small session unless it asks for another size")
                    .doesNotContain(McpConfiguration.SIZES)
                    // The environments, one to a line, from gommage.sessions.environments.
                    .contains("\npython (python, shell): no network\n")
                    .contains("\npython-pip (python, shell): only pypi.org and files.pythonhosted.org\n")
                    .contains("\nweb (python): any public host\n")
                    .doesNotContain(McpConfiguration.ENVIRONMENTS)
                    .contains("no network unless a session's environment gives some")
                    .contains("through a proxy that is already set in HTTP_PROXY and HTTPS_PROXY")
                    .contains("uploads one of up to 1024 MB")
                    .doesNotContain("${")
                    // Claude Code shows an agent no more than this.
                    .hasSizeLessThan(4096);
            assertThat(client.listTools().tools()).allSatisfy(tool -> {
                assertThat(server.instructions()).contains(tool.name());
                assertThat(tool.description()).hasSizeLessThan(4096);
            });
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
        HttpRequest request = request("/api/v1/jobs")
                .header("Origin", "http://evil.example")
                .build();

        assertThat(http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
    }

    // ---- helpers ----------------------------------------------------------------------------

    private McpSyncClient client() {
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                .endpoint("/mcp")
                .requestBuilder(HttpRequest.newBuilder().header("Authorization", testKey.bearer()))
                .build();
        return McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build();
    }

    /** A JSON-RPC request as curl or Postman would send it, with no MCP client in between. */
    private HttpResponse<String> postToMcp(String body, String origin) throws IOException, InterruptedException {
        HttpRequest.Builder request = request("/mcp")
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (origin != null) {
            request.header("Origin", origin);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", testKey.bearer());
    }
}
