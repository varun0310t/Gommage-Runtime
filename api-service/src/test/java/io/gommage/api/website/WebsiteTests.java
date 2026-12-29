package io.gommage.api.website;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.gommage.api.TestcontainersConfiguration;
import io.gommage.api.auth.ApiKeys;
import io.gommage.api.auth.Caller;
import io.gommage.api.auth.Endpoint;
import io.gommage.api.website.Browser.Answer;
import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.common.session.NetworkLevel;
import io.gommage.common.session.SessionEndReason;
import io.gommage.jobstore.Job;
import io.gommage.jobstore.JobRepository;
import io.gommage.jobstore.Session;
import io.gommage.jobstore.SessionRepository;
import java.net.http.HttpRequest.BodyPublishers;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Over HTTP, as the website's pages ask, with cookies and redirects and a small GitHub to sign in with. */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            "gommage.workers.lost-check-every=1h",
            "gommage.sign-up.github.client-id=" + FakeGitHub.CLIENT_ID,
            "gommage.sign-up.github.client-secret=" + FakeGitHub.CLIENT_SECRET,
            // Everyone below but the stranger.
            "gommage.sign-up.github-names=Newcomer,renamed-before,renamed-after,taken-name,twins,owner,friend"
        })
@Import(TestcontainersConfiguration.class)
class WebsiteTests {

    private static final FakeGitHub GITHUB = new FakeGitHub();
    private static final String KEYS = "/website/keys";
    private static final String JOBS = "/website/jobs";

    @LocalServerPort
    private int port;

    @Autowired
    private ApiKeys keys;

    @Autowired
    private JobRepository jobs;

    @Autowired
    private SessionRepository sessions;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RequestMappingHandlerMapping requestMappingHandlerMapping;

    /** Of an account that was made with a command, as each test gets a new one. */
    private String account;

    private String key;

    @DynamicPropertySource
    static void useTheSmallGitHub(DynamicPropertyRegistry registry) {
        registry.add("gommage.sign-up.github.url", GITHUB::url);
        registry.add("gommage.sign-up.github.api-url", GITHUB::url);
    }

    @AfterAll
    static void stopTheSmallGitHub() {
        GITHUB.close();
    }

    @BeforeEach
    void makeAnAccountWithTheCommand() {
        account = "account-" + UUID.randomUUID();
        key = keys.create(account, "claude-code");
    }

    // ---- signing in with GitHub ---------------------------------------------------------------

    @Test
    void theFirstSignInMakesAnAccountAndTheSecondFindsIt() {
        GITHUB.isUsedBy(1, "newcomer");
        assertThat(accountsCalled("newcomer")).isZero();

        Browser first = browser();
        assertThat(first.signInWithGitHub().path()).isEqualTo("/");
        Browser second = browser();
        assertThat(second.signInWithGitHub().path()).isEqualTo("/");

        assertThat(first.get("/website/visitor").body()).isEqualTo("""
                {"visitor":{"accountName":"newcomer","keyName":null,"managesKeys":true},"gitHub":true}""");
        assertThat(second.account()).isEqualTo("newcomer");
        assertThat(accountsCalled("newcomer")).isEqualTo(1);
        // Who someone is on GitHub is public, so there is nothing to ask permission for.
        assertThat(GITHUB.lastAsked()).doesNotContainKey("scope").containsEntry("code_challenge_method", "S256");
    }

    /** By their number. Someone else can take a name that is free again, and must not get the account with it. */
    @Test
    void anAccountStaysWithItsPersonWhenTheyRenameThemselves() {
        GITHUB.isUsedBy(2, "renamed-before");
        Browser before = browser();
        before.signInWithGitHub();
        assertThat(before.makeKey("their-agent").status()).isEqualTo(201);

        GITHUB.isUsedBy(2, "renamed-after");
        Browser after = browser();
        after.signInWithGitHub();
        GITHUB.isUsedBy(3, "renamed-before");
        Browser someoneElse = browser();
        someoneElse.signInWithGitHub();

        assertThat(after.account()).isEqualTo("renamed-before");
        assertThat(keysThatWork(after)).containsExactly("their-agent");
        assertThat(someoneElse.account()).isEqualTo("renamed-before-2");
        assertThat(keysThatWork(someoneElse)).isEmpty();
        assertThat(accountsCalled("renamed-after")).isZero();
    }

    @Test
    void anAccountFromTheCommandIsNotGivenToWhoeverHasItsNameOnGitHub() {
        keys.create("taken-name", "laptop");
        GITHUB.isUsedBy(4, "taken-name");
        Browser browser = browser();

        browser.signInWithGitHub();

        assertThat(browser.account()).isEqualTo("taken-name-2");
        assertThat(keysThatWork(browser)).isEmpty();
    }

    @Test
    void someoneWhoIsNotOnTheListIsRefusedAndGetsNoAccount() {
        GITHUB.isUsedBy(5, "stranger");
        Browser browser = browser();

        assertThat(browser.signInWithGitHub().path()).isEqualTo("/sign-in?problem=not-listed");

        assertThat(browser.account()).isNull();
        assertThat(browser.get(JOBS).status()).isEqualTo(401);
        assertThat(accountsCalled("stranger")).isZero();
        assertThat(jdbc.queryForObject("select count(*) from users where github_id = 5", Integer.class)).isZero();
    }

    @Test
    void cancellingOnGitHubLeadsBackToTheSignInPage() {
        GITHUB.isCancelled();

        assertThat(browser().signInWithGitHub().path()).isEqualTo("/sign-in?problem=cancelled");
    }

    @Test
    void severalFirstSignInsAtOnceMakeOneAccount() throws Exception {
        GITHUB.isUsedBy(6, "twins");
        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            List<Future<String>> accounts = threads.invokeAll(Collections.nCopies(8, () -> {
                Browser browser = browser();
                browser.signInWithGitHub();
                return browser.account();
            }));
            for (Future<String> signedIn : accounts) {
                assertThat(signedIn.get()).isEqualTo("twins");
            }
        }

        assertThat(jdbc.queryForObject("select count(*) from accounts where name like 'twins%'", Integer.class))
                .isEqualTo(1);
    }

    // ---- signing in with a key ----------------------------------------------------------------

    /** Otherwise a leaked key could be used to make more keys, and to revoke those of its owner. */
    @Test
    void aKeyShowsTheWorkButOpensNoKeys() {
        Browser browser = browser();

        assertThat(browser.signInWith("  " + key + " ").status()).isEqualTo(204);

        Answer visitor = browser.get("/website/visitor");
        assertThat(visitor.<String>read("$.visitor.accountName")).isEqualTo(account);
        assertThat(visitor.<String>read("$.visitor.keyName")).isEqualTo("claude-code");
        assertThat(visitor.<Boolean>read("$.visitor.managesKeys")).isFalse();
        assertThat(browser.get(JOBS).status()).isEqualTo(200);
        assertThat(browser.get(KEYS).status()).isEqualTo(403);
        assertThat(browser.makeKey("another").status()).isEqualTo(403);
        assertThat(browser.revokeKey("claude-code").status()).isEqualTo(403);
        assertThat(jdbc.queryForList(
                        "select k.name from api_keys k join accounts a on a.id = k.account_id where a.name = ?",
                        String.class,
                        account))
                .containsExactly("claude-code");
        assertThat(keys.callerOf(key)).isPresent();
    }

    @Test
    void aKeyThatDoesNotWorkSignsNobodyIn() {
        keys.revoke(account, "claude-code");
        String ofASession = "gmf_" + key.substring("gmg_".length());

        for (String wrong : List.of(key, ofASession, "nonsense", "")) {
            Browser browser = browser();

            assertThat(browser.signInWith(wrong).status()).as(wrong).isEqualTo(401);

            assertThat(browser.account()).as(wrong).isNull();
            assertThat(browser.get(JOBS).status()).as(wrong).isEqualTo(401);
        }
    }

    @Test
    void revokingAKeySignsOutWhoCameInWithIt() {
        Browser browser = browser();
        browser.signInWith(key);
        assertThat(browser.get(JOBS).status()).isEqualTo(200);

        keys.revoke(account, "claude-code");

        assertThat(browser.get(JOBS).status()).isEqualTo(401);
        assertThat(browser.account()).isNull();
    }

    // ---- keys ---------------------------------------------------------------------------------

    @Test
    void aNewKeyIsShownOnceAndWorksUntilItIsRevoked() {
        Browser owner = owner();

        Answer made = owner.makeKey("  short-lived ");

        assertThat(made.status()).isEqualTo(201);
        assertThat(made.<String>read("$.name")).isEqualTo("short-lived");
        String newKey = made.read("$.key");
        // Not to be found in the browser's cache either.
        assertThat(made.header("Cache-Control")).contains("no-store");
        assertThat(owner.get(KEYS).body()).contains("short-lived").doesNotContain("gmg_");
        assertThat(asAnAgent(newKey)).isEqualTo(200);

        assertThat(owner.revokeKey("short-lived").status()).isEqualTo(204);
        assertThat(owner.revokeKey("short-lived").status()).isEqualTo(204);

        assertThat(owner.get(KEYS).<List<String>>read("$[?(@.name == 'short-lived')].revokedAt"))
                .singleElement()
                .isNotNull();
        assertThat(asAnAgent(newKey)).isEqualTo(401);
    }

    @Test
    void nobodySeesOrRevokesTheKeysOfAnotherAccount() {
        Browser owner = owner();
        owner.makeKey("only-mine");
        String ofBoth = owner.makeKey("of-both").read("$.key");
        GITHUB.isUsedBy(8, "friend");
        Browser friend = browser();
        friend.signInWithGitHub();

        assertThat(keysThatWork(friend)).isEmpty();
        friend.makeKey("of-both");
        friend.revokeKey("of-both");
        friend.revokeKey("only-mine");

        assertThat(keysThatWork(friend)).isEmpty();
        assertThat(keysThatWork(owner)).contains("of-both", "only-mine");
        assertThat(asAnAgent(ofBoth)).isEqualTo(200);
    }

    @Test
    void aNameThatCannotBeUsedIsExplained() {
        Browser owner = owner();
        owner.makeKey("twice");

        Answer spaces = owner.makeKey("my key");
        assertThat(spaces.status()).isEqualTo(400);
        assertThat(JsonPath.<String>read(spaces.body(), "$.detail")).startsWith("'my key' cannot be the name of a key.");

        Answer twice = owner.makeKey("twice");
        assertThat(twice.status()).isEqualTo(400);
        assertThat(JsonPath.<String>read(twice.body(), "$.detail")).startsWith("There already is a key called twice.");

        assertThat(owner.post(KEYS, "application/json", "{}").status()).isEqualTo(400);
    }

    // ---- the work -----------------------------------------------------------------------------

    @Test
    void theWorkIsWhatTheAgentsOfTheAccountDid() {
        Caller agent = keys.callerOf(key).orElseThrow();
        UUID failed = finishedJob(agent, "import os\nos._exit(3)", JobStatus.FAILED, FailureReason.NON_ZERO_EXIT, 3, "", "why");
        jobs.save(job(agent, "print('later')"));
        sessions.end(session(agent, "python-pip"), SessionEndReason.IDLE_TIMEOUT, Instant.now());
        session(agent, "python");
        sessions.end(session(agent, "python-data"), SessionEndReason.CLOSED, Instant.now());
        Caller stranger = keys.callerOf(keys.create("stranger-" + UUID.randomUUID(), "their-agent")).orElseThrow();
        UUID theirs = finishedJob(stranger, "print('secret')", JobStatus.SUCCEEDED, null, 0, "secret", "");
        session(stranger, "python");
        Browser browser = browser();
        browser.signInWith(key);

        Answer list = browser.get(JOBS);
        assertThat(list.<List<String>>read("$.jobs[*].label")).containsExactly("print('later')", "os._exit(3)");
        assertThat(list.<List<String>>read("$.jobs[*].createdBy")).containsOnly("claude-code");
        assertThat(list.<List<Integer>>read("$.jobs[*].durationMs")).containsExactly(null, 412);
        assertThat(list.<Integer>read("$.jobs[1].exitCode")).isEqualTo(3);
        assertThat(list.<String>read("$.jobs[1].failureReason")).isEqualTo("NON_ZERO_EXIT");
        // What has not ended comes first, then what ended last.
        assertThat(browser.get("/website/sessions").<List<String>>read("$.sessions[*].environment"))
                .containsExactly("python", "python-data", "python-pip");

        Answer job = browser.get(JOBS + "/" + failed);
        assertThat(job.<String>read("$.code")).isEqualTo("import os\nos._exit(3)");
        assertThat(job.<String>read("$.stderr")).isEqualTo("why");
        assertThat(job.<Integer>read("$.memoryMb")).isEqualTo(256);
        for (UUID notThere : List.of(theirs, UUID.randomUUID())) {
            Answer refused = browser.get(JOBS + "/" + notThere);
            assertThat(refused.status()).isEqualTo(404);
            assertThat(refused.body()).doesNotContain("secret");
        }
    }

    @Test
    void theListsGoOnOnFurtherPages() {
        Caller agent = keys.callerOf(key).orElseThrow();
        for (int i = 1; i <= 21; i++) {
            jobs.save(job(agent, "print(" + i + ")"));
        }
        Browser browser = browser();
        browser.signInWith(key);

        Answer newest = browser.get(JOBS);
        assertThat(newest.<List<String>>read("$.jobs[*].label")).hasSize(20).startsWith("print(21)");
        assertThat(newest.<Integer>read("$.totalPages")).isEqualTo(2);
        assertThat(browser.get(JOBS + "?page=1").<List<String>>read("$.jobs[*].label")).containsExactly("print(1)");
        assertThat(browser.get(JOBS + "?page=2").<List<String>>read("$.jobs[*].label")).isEmpty();
        for (String wrong : List.of("-1", "2147483647", "nonsense")) {
            assertThat(browser.get(JOBS + "?page=" + wrong).status()).as(wrong).isEqualTo(400);
            assertThat(browser.get("/website/sessions?page=" + wrong).status()).as(wrong).isEqualTo(400);
        }
    }

    // ---- the pages ----------------------------------------------------------------------------

    /** Also at the address of a job, which someone may open directly. What the page shows still takes a sign-in. */
    @Test
    void everyPageIsTheSameFileAndRunsNoScriptButOurs() {
        String start = browser().get("/").body();
        assertThat(start).contains("<div id=\"root\">");

        assertThat(pages()).contains(new Endpoint("GET", "/jobs/{id}"));
        for (Endpoint page : pages()) {
            Answer answer = browser().get(page.path(UUID.randomUUID().toString()));

            assertThat(answer.status()).as(page.toString()).isEqualTo(200);
            assertThat(answer.body()).as(page.toString()).isEqualTo(start);
            assertThat(answer.header("Content-Security-Policy"))
                    .contains("default-src 'none'; script-src 'self';")
                    .doesNotContain("unsafe");
            // Or a browser would go on with the script of an older version.
            assertThat(answer.header("Cache-Control")).contains("no-store");
        }
    }

    @Test
    void theScriptAndTheRestAreThereForEveryone() {
        Browser browser = browser();
        List<String> parts = Pattern.compile("(?:src|href)=\"([^\"]+)\"")
                .matcher(browser.get("/").body())
                .results()
                .map(part -> part.group(1))
                .toList();
        assertThat(parts).hasSize(3).contains("/icon.svg");

        for (String part : parts) {
            Answer answer = browser.get(part);
            assertThat(answer.status()).as(part).isEqualTo(200);
            if (part.startsWith("/assets/")) {
                assertThat(answer.header("Cache-Control")).contains("max-age=31536000", "immutable");
            }
        }
    }

    // ---- two separate doors -------------------------------------------------------------------

    /** Else a page of another site, open in the same browser, could run code with someone's sign-in. */
    @Test
    void theSignInOpensNothingOfTheApi() {
        Browser owner = owner();
        List<Endpoint> api = Endpoint.ofTheApi(requestMappingHandlerMapping);
        assertThat(api).hasSizeGreaterThanOrEqualTo(14);

        for (Endpoint endpoint : api) {
            String path = endpoint.path(UUID.randomUUID().toString());
            assertThat(owner.send(owner.request(path).method(endpoint.method(), BodyPublishers.noBody())).status())
                    .as(endpoint.toString())
                    .isEqualTo(401);
        }
        assertThat(owner.send(owner.request("/mcp").POST(BodyPublishers.ofString("{}"))).status()).isEqualTo(401);
        assertThat(owner.account()).isEqualTo("owner");
    }

    @Test
    void everythingButTheVisitorAsksForASignInAndAKeyInTheHeaderIsNone() {
        List<Endpoint> website = new ArrayList<>(Endpoint.ofTheWebsite(requestMappingHandlerMapping));
        website.removeAll(pages());
        assertThat(website.remove(new Endpoint("GET", "/website/visitor"))).isTrue();
        assertThat(website).contains(new Endpoint("GET", JOBS + "/{id}"), new Endpoint("POST", KEYS));

        for (Endpoint endpoint : website) {
            Browser browser = browser();
            browser.get("/website/visitor");
            String csrfToken = browser.cookie(Browser.CSRF_COOKIE).getValue();
            Answer refused = browser.send(browser.request(endpoint.path(UUID.randomUUID().toString()))
                    .header("Authorization", "Bearer " + key)
                    .header(Browser.CSRF_HEADER, csrfToken)
                    .method(endpoint.method(), BodyPublishers.noBody()));
            assertThat(refused.status()).as(endpoint.toString()).isEqualTo(401);
        }
    }

    /** A sign-in leads to the start page, and not to the JSON that was asked for before it. */
    @Test
    void whatWasRefusedIsForgotten() {
        Browser browser = browser();
        assertThat(browser.get(JOBS).status()).isEqualTo(401);
        assertThat(browser.makeKey("never-made").status()).isEqualTo(401);
        assertThat(browser.cookie("gommage-session")).isNull();

        GITHUB.isUsedBy(7, "owner");
        assertThat(browser.signInWithGitHub().path()).isEqualTo("/");

        assertThat(keysThatWork(browser)).doesNotContain("never-made");
    }

    /** Its browser can be made to send the cookies along, but the other site cannot read them. */
    @ParameterizedTest
    @ValueSource(strings = {KEYS, KEYS + "/still-mine/revoke", "/website/sign-out", "/website/sign-in"})
    void anotherSiteDoesNothingWithSomeonesSignIn(String action) {
        Browser owner = owner();
        owner.makeKey("still-mine");

        for (String token : new String[] {null, "guessed"}) {
            var request = owner.request(action)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(BodyPublishers.ofString("name=planted&key=" + key + "&_csrf=" + token));
            if (token != null) {
                request.header(Browser.CSRF_HEADER, token);
            }
            assertThat(owner.send(request).status()).isEqualTo(403);
        }

        assertThat(owner.account()).isEqualTo("owner");
        assertThat(keysThatWork(owner)).contains("still-mine").doesNotContain("planted");
    }

    @Test
    void afterSigningOutNothingIsLeft() {
        Browser owner = owner();
        assertThat(owner.cookie("gommage-session").isHttpOnly()).isTrue();
        assertThat(owner.get(KEYS).header("Cache-Control")).contains("no-store");

        assertThat(owner.post("/website/sign-out").status()).isEqualTo(204);

        assertThat(owner.account()).isNull();
        assertThat(owner.get(KEYS).status()).isEqualTo(401);
        // And someone else can sign in without closing the browser first.
        assertThat(owner.signInWith(key).status()).isEqualTo(204);
        assertThat(owner.account()).isEqualTo(account);
    }

    // -------------------------------------------------------------------------------------------

    private Browser browser() {
        return new Browser(port);
    }

    /** The other addresses of the website all begin with /website/, and answer the script in the pages. */
    private List<Endpoint> pages() {
        return Endpoint.ofTheWebsite(requestMappingHandlerMapping).stream()
                .filter(endpoint -> !endpoint.pattern().startsWith("/website/"))
                .toList();
    }

    private Browser owner() {
        GITHUB.isUsedBy(7, "owner");
        Browser browser = browser();
        assertThat(browser.signInWithGitHub().path()).isEqualTo("/");
        return browser;
    }

    private static List<String> keysThatWork(Browser browser) {
        return browser.get(KEYS).read("$[?(@.revokedAt == null)].name");
    }

    /** What the API answers to someone who has this key. */
    private int asAnAgent(String agentsKey) {
        Browser curl = browser();
        return curl.send(curl.request("/api/v1/jobs").header("Authorization", "Bearer " + agentsKey)).status();
    }

    private int accountsCalled(String name) {
        return jdbc.queryForObject("select count(*) from accounts where name = ?", Integer.class, name);
    }

    private static Job job(Caller owner, String code) {
        return new Job(owner.accountId(), owner.keyName(), "python", code, null, 500, 256, 10);
    }

    private UUID finishedJob(
            Caller owner, String code, JobStatus status, FailureReason reason, int exitCode, String stdout, String stderr) {
        UUID id = jobs.save(job(owner, code)).getId();
        jobs.claim(id, "w1", Instant.now());
        assertThat(jobs.finish(id, "w1", status, reason, exitCode, stdout, stderr, false, 412L, Instant.now()))
                .isEqualTo(1);
        return id;
    }

    private UUID session(Caller owner, String environment) {
        String filesKey = "gmf_" + UUID.randomUUID();
        return sessions.save(new Session(owner.accountId(), owner.keyName(), filesKey, environment, NetworkLevel.OFF,
                        List.of(), "small", 500, 512, 256, 64, 600, 3600, "w1"))
                .getId();
    }
}
