package io.gommage.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import io.gommage.api.TestKey;
import io.gommage.api.TestcontainersConfiguration;
import io.gommage.jobstore.AccountRepository;
import io.gommage.jobstore.ApiKeyRepository;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/** All but one of the tests use the API's own database connection, instead of starting a command's. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "gommage.workers.lost-check-every=1h")
@ExtendWith(OutputCaptureExtension.class)
class KeyCommandsTests {

    @Autowired
    private ApiKeys keys;

    @Autowired
    private ApiKeyRepository rows;

    @Autowired
    private AccountRepository accounts;

    @Autowired
    private JdbcConnectionDetails database;

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    /** So that no test sees another's account. */
    private final String account = "account-" + UUID.randomUUID();

    @Test
    void createKeyMakesTheAccountAndPrintsOnlyTheKey() {
        assertThat(execute("create-key", account, "claude-code")).isZero();

        String key = printed().strip();
        Caller caller = keys.callerOf(key).orElseThrow();
        assertThat(caller.accountId()).isEqualTo(accounts.findByName(account).orElseThrow().getId());
        assertThat(caller.keyName()).isEqualTo("claude-code");
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("shown only this once");
        // The database cannot give the key away.
        assertThat(rows.findAll()).noneMatch(row -> row.getHash().contains(key) || key.contains(row.getHash()));
    }

    @Test
    void theKeysOfOneAccountLeadToTheSameAccount() {
        String first = keys.create(account, "claude-code");
        String second = keys.create(account, "agent-2");
        String friends = keys.create(account + "-friend", "claude-code");

        UUID shared = keys.callerOf(first).orElseThrow().accountId();
        assertThat(keys.callerOf(second).orElseThrow().accountId()).isEqualTo(shared);
        assertThat(keys.callerOf(friends).orElseThrow().accountId()).isNotEqualTo(shared);
    }

    @Test
    void aNameIsUsedOnlyOnceAlsoAfterItsKeyIsRevoked() {
        keys.create(account, "laptop");
        keys.revoke(account, "laptop");

        assertThat(execute("create-key", account, "laptop")).isEqualTo(1);

        assertThat(printed()).isEmpty();
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("There already is a key called laptop");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "a b", "a/b", "-a", "a\nb", "a'b", "ü"})
    void aNameThatIsHardToTypeIsRefused(String name) {
        assertThat(execute("create-key", account, name)).isEqualTo(1);
        assertThat(execute("create-key", name, "laptop")).isEqualTo(1);

        assertThat(printed()).isEmpty();
        assertThat(accounts.findByName(account)).isEmpty();
    }

    @Test
    void revokeKeyStopsThatKeyOnly() {
        String revoked = keys.create(account, "laptop");
        String other = keys.create(account, "phone");

        assertThat(execute("revoke-key", account, "laptop")).isZero();

        assertThat(keys.callerOf(revoked)).isEmpty();
        assertThat(keys.callerOf(other)).isPresent();
    }

    @Test
    void revokingAKeyThatIsNotThereSaysSo() {
        assertThat(execute("revoke-key", account, "laptop")).isEqualTo(1);
        assertThat(err.toString(StandardCharsets.UTF_8))
                .contains("Account " + account + " has no key called laptop that still works.");
    }

    @Test
    void listKeysShowsNamesAndTimesButNoKey() {
        String works = keys.create(account, "claude-code");
        String revoked = keys.create(account, "old");
        keys.revoke(account, "old");

        assertThat(execute("list-keys")).isZero();

        List<String> lines = printed().lines().filter(line -> line.startsWith(account)).toList();
        assertThat(lines).hasSize(2);
        // The time it was made, and for a revoked key the time of that.
        assertThat(lines.get(0)).matches(account + " +claude-code +\\S+Z *");
        assertThat(lines.get(1)).matches(account + " +old +\\S+Z +\\S+Z");
        assertThat(printed()).doesNotContain(works).doesNotContain(revoked).doesNotContain("gmg_");
    }

    /** The way main runs it, with a Spring application of its own. */
    @Test
    void aCommandNeedsTheDatabaseAndNothingElse(CapturedOutput output) {
        int exitCode = KeyCommands.run(
                "create-key", account, "laptop",
                "--spring.datasource.url=" + database.getJdbcUrl(),
                "--spring.datasource.username=" + database.getUsername(),
                "--spring.datasource.password=" + database.getPassword(),
                // Nothing listens there.
                "--spring.kafka.bootstrap-servers=localhost:1");

        assertThat(exitCode).isZero();
        // Among what this test's own application logs.
        List<String> printed = output.getOut().lines().filter(line -> line.startsWith("gmg_")).toList();
        assertThat(printed).hasSize(1);
        assertThat(keys.callerOf(printed.getFirst())).isPresent();
    }

    @ParameterizedTest
    @ValueSource(strings = {"create-key", "create-key varun", "create-key varun laptop extra", "revoke-key varun",
        "list-keys varun", "create-keys varun laptop", "help"})
    void aCommandWrittenWrongShowsHowToWriteItAndNeedsNoDatabase(String line, CapturedOutput output) {
        assertThat(KeyCommands.isCommand(line.split(" "))).isTrue();

        assertThat(KeyCommands.run(line.split(" "))).isEqualTo(2);

        assertThat(output.getErr()).contains("create-key <account> <key name>");
    }

    @Test
    void theApiStartsWithoutWordsOrWithOptionsOnly() {
        assertThat(KeyCommands.isCommand()).isFalse();
        assertThat(KeyCommands.isCommand("--server.port=9090")).isFalse();
        assertThat(KeyCommands.isCommand("--server.port=9090", "list-keys")).isTrue();
    }

    /** A new API has no key, and TestKey made one for this one. */
    @Test
    void anyTellsWhetherSomeKeyWorks() {
        assertThat(keys.any()).isTrue();
        assertThat(keys.list()).anyMatch(key -> key.getAccount().equals(TestKey.ACCOUNT));
    }

    private int execute(String... words) {
        return new KeyCommands(keys, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8)).execute(List.of(words));
    }

    private String printed() {
        return out.toString(StandardCharsets.UTF_8);
    }
}
