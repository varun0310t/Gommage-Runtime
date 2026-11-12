package io.gommage.api.job;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.gommage.api.TestcontainersConfiguration;
import io.gommage.common.job.JobStatus;
import java.io.UnsupportedEncodingException;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Runs the whole API (controller, validation, JPA, Flyway migration) against a real PostgreSQL.
 * Starting the application also checks that the migration and the Job entity agree.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class JobApiTests {

    private static final String JOBS = "/api/v1/jobs";
    private static final String HELLO = """
            {"language": "python", "code": "print('hello')"}""";

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JobRepository jobs;

    @BeforeEach
    void deleteJobs() {
        jobs.deleteAll();
    }

    @Test
    void submitAcceptsTheJobAndReportsItSucceeded() throws Exception {
        MvcTestResult result = submit(HELLO);

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("SUCCEEDED");
        String id = idOf(result);
        assertThat(result.getResponse().getHeader("Location")).isEqualTo(JOBS + "/" + id);
        assertThat(jobs.findById(UUID.fromString(id))).isPresent();
    }

    @Test
    void getReturnsTheResultOfASubmittedJob() throws Exception {
        String id = idOf(submit(HELLO));

        MvcTestResult result = mvc.get().uri(JOBS + "/" + id).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.id").isEqualTo(id);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("SUCCEEDED");
        assertThat(result).bodyJson().extractingPath("$.exitCode").isEqualTo(0);
        assertThat(result).bodyJson().extractingPath("$.stdout").isEqualTo("");
        assertThat(result).bodyJson().extractingPath("$.stderr").isEqualTo("");
        assertThat(result).bodyJson().extractingPath("$.outputTruncated").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.createdAt").isNotNull();
        assertThat(result).bodyJson().extractingPath("$.startedAt").isNotNull();
        assertThat(result).bodyJson().extractingPath("$.finishedAt").isNotNull();
    }

    @Test
    void submitStoresTheRequestAndFillsMissingLimitsWithDefaults() throws Exception {
        String id = idOf(submit("""
                {"language": "python", "code": "print(input())", "stdin": "hi", "limits": {"memoryMb": 512}}"""));

        Job job = jobs.findById(UUID.fromString(id)).orElseThrow();
        assertThat(job.getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(job.getLanguage()).isEqualTo("python");
        assertThat(job.getCode()).isEqualTo("print(input())");
        assertThat(job.getStdin()).isEqualTo("hi");
        assertThat(job.getCpuMillis()).isEqualTo(500);
        assertThat(job.getMemoryMb()).isEqualTo(512);
        assertThat(job.getTimeoutSec()).isEqualTo(10);
    }

    @Test
    void submitAcceptsLimitsAtTheServerMaximum() {
        assertThat(submit("""
                {"language": "python", "code": "x", "limits": {"cpuMillis": 2000, "memoryMb": 1024, "timeoutSec": 60}}"""))
                .hasStatus(HttpStatus.ACCEPTED);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"code\": \"print(1)\"}",
        "{\"language\": \"python\"}",
        "{\"language\": \"python\", \"code\": \"  \"}",
        "{\"language\": \"ruby\", \"code\": \"puts 1\"}",
        "{\"language\": \"python\", \"code\": \"x\", \"limits\": {\"cpuMillis\": 2001}}",
        "{\"language\": \"python\", \"code\": \"x\", \"limits\": {\"memoryMb\": 1025}}",
        "{\"language\": \"python\", \"code\": \"x\", \"limits\": {\"timeoutSec\": 61}}",
        "{\"language\": \"python\", \"code\": \"x\", \"limits\": {\"memoryMb\": 0}}",
        "{\"language\": \"python\", \"code\": ",
    })
    void submitRejectsAnInvalidRequest(String body) {
        assertThat(submit(body)).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(jobs.count()).isZero();
    }

    @Test
    void submitRejectsCodeOverTheSizeLimit() {
        String code = "#".repeat(65537);

        MvcTestResult result = submit("{\"language\": \"python\", \"code\": \"" + code + "\"}");

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(jobs.count()).isZero();
    }

    @Test
    void aValidationErrorNamesTheField() {
        MvcTestResult result = submit("{\"language\": \"python\"}");

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.errors.code").isNotNull();
    }

    @Test
    void getReturns404ForAnUnknownJob() {
        assertThat(mvc.get().uri(JOBS + "/" + UUID.randomUUID())).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void getReturns400ForAnIdThatIsNotAUuid() {
        assertThat(mvc.get().uri(JOBS + "/not-a-uuid")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void listReturnsJobsNewestFirstInPages() throws Exception {
        String first = idOf(submit(HELLO));
        String second = idOf(submit(HELLO));
        String third = idOf(submit(HELLO));

        MvcTestResult pageOne = mvc.get().uri(JOBS + "?size=2").exchange();
        assertThat(pageOne).hasStatusOk();
        assertThat(pageOne).bodyJson().extractingPath("$.jobs[*].id").asArray().containsExactly(third, second);
        assertThat(pageOne).bodyJson().extractingPath("$.totalJobs").isEqualTo(3);
        assertThat(pageOne).bodyJson().extractingPath("$.totalPages").isEqualTo(2);

        MvcTestResult pageTwo = mvc.get().uri(JOBS + "?size=2&page=1").exchange();
        assertThat(pageTwo).bodyJson().extractingPath("$.jobs[*].id").asArray().containsExactly(first);
    }

    @Test
    void listFiltersByStatus() throws Exception {
        String id = idOf(submit(HELLO));

        assertThat(mvc.get().uri(JOBS + "?status=SUCCEEDED"))
                .bodyJson().extractingPath("$.jobs[*].id").asArray().containsExactly(id);
        assertThat(mvc.get().uri(JOBS + "?status=QUEUED"))
                .bodyJson().extractingPath("$.jobs").asArray().isEmpty();
        // An empty status means no filter, as in /api/v1/jobs?status=&page=0
        assertThat(mvc.get().uri(JOBS + "?status=&page=0"))
                .bodyJson().extractingPath("$.jobs[*].id").asArray().containsExactly(id);
    }

    @ParameterizedTest
    @ValueSource(strings = {"?status=BOGUS", "?page=-1", "?size=0", "?size=101"})
    void listRejectsInvalidParameters(String query) {
        assertThat(mvc.get().uri(JOBS + query)).hasStatus(HttpStatus.BAD_REQUEST);
    }

    private MvcTestResult submit(String body) {
        return mvc.post().uri(JOBS).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private static String idOf(MvcTestResult result) throws UnsupportedEncodingException {
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }
}
