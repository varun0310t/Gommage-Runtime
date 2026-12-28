package io.gommage.api.auth;

import io.gommage.jobstore.ListedKey;
import io.gommage.jobstore.StandaloneJobStoreConfiguration;
import java.io.PrintStream;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;

/**
 * What whoever runs the server manages keys with. A command needs the database and nothing else, so
 * no web server starts, and Kafka may be down.
 */
public final class KeyCommands {

    private static final String USAGE = """
            The commands are:
              create-key <account> <key name>   make a key, and the account if it is new
              revoke-key <account> <key name>   stop a key from working
              list-keys                         show every account's keys""";

    /** Each with how many words follow it. */
    private static final Map<String, Integer> COMMANDS = Map.of("create-key", 2, "revoke-key", 2, "list-keys", 0);

    private final ApiKeys keys;
    private final PrintStream out;
    private final PrintStream err;

    KeyCommands(ApiKeys keys, PrintStream out, PrintStream err) {
        this.keys = keys;
        this.out = out;
        this.err = err;
    }

    /** Also for a word that is no command, so that a typing mistake does not start the API. */
    public static boolean isCommand(String... args) {
        return !words(args).isEmpty();
    }

    /** @return the exit code: 0 if it worked, 1 if not, 2 if this is not how a command is written */
    public static int run(String... args) {
        List<String> words = words(args);
        if (!Integer.valueOf(words.size() - 1).equals(COMMANDS.get(words.getFirst()))) {
            System.err.println(USAGE);
            return 2;
        }
        // Without its usual log, so that the key is all that create-key prints.
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Database.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .logStartupInfo(false)
                .properties("logging.level.root=warn")
                .run(args)) {
            return new KeyCommands(context.getBean(ApiKeys.class), System.out, System.err).execute(words);
        }
    }

    int execute(List<String> words) {
        try {
            switch (words.getFirst()) {
                case "create-key" -> create(words.get(1), words.get(2));
                case "revoke-key" -> revoke(words.get(1), words.get(2));
                default -> list();
            }
            return 0;
        } catch (ApiKeyException e) {
            err.println(e.getMessage());
            return 1;
        }
    }

    /** The key alone goes to the standard output, so a script can catch it. */
    private void create(String account, String name) {
        out.println(keys.create(account, name));
        err.println("The key is shown only this once. Send it with every request, as 'Authorization: Bearer <key>'.");
    }

    private void revoke(String account, String name) {
        keys.revoke(account, name);
        out.println("Revoked. " + name + " of " + account + " no longer works.");
    }

    private void list() {
        String row = "%-20s  %-20s  %-20s  %s%n";
        out.printf(row, "ACCOUNT", "KEY", "CREATED", "REVOKED");
        for (ListedKey key : keys.list()) {
            out.printf(row, key.getAccount(), key.getName(), toTheSecond(key.getCreatedAt()),
                    key.getRevokedAt() == null ? "" : toTheSecond(key.getRevokedAt()));
        }
    }

    /** Without the options, such as --spring.datasource.url=..., which are for Spring. */
    private static List<String> words(String... args) {
        return Stream.of(args).filter(arg -> !arg.startsWith("--")).toList();
    }

    private static Instant toTheSecond(Instant time) {
        return time.truncatedTo(ChronoUnit.SECONDS);
    }

    /** Not marked as a configuration, or the API would find it and use it too. */
    @Import({StandaloneJobStoreConfiguration.class, ApiKeys.class})
    private static class Database {
    }
}
