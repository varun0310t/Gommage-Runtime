package io.gommage.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import io.gommage.api.TestcontainersConfiguration;
import io.gommage.jobstore.AccountRepository;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.TestPropertySource;

/** What V9 does with the jobs and sessions that are there already. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "gommage.workers.lost-check-every=1h")
class OwnerMigrationTests {

    @Autowired
    private DataSource dataSource;

    @Autowired
    private AccountRepository accounts;

    /** In a transaction that is never committed, so nothing of it stays. */
    @Test
    void jobsAndSessionsFromBeforeGoToTheLegacyAccount() throws Exception {
        List<Resource> migrations = migrations();
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            jdbc.execute("create schema before_v9; set local search_path to before_v9");
            for (Resource migration : migrations.subList(0, 8)) {
                jdbc.execute(migration.getContentAsString(StandardCharsets.UTF_8));
            }
            jdbc.execute("""
                    insert into jobs (id, status, language, code, cpu_millicores, memory_mb, timeout_sec)
                    values (gen_random_uuid(), 'SUCCEEDED', 'python', 'print(1)', 500, 256, 10);
                    insert into sessions (id, status, environment, cpu_millicores, memory_mb, idle_timeout_sec,
                                          max_lifetime_sec, worker_id, workspace_mb, processes, network, allowed_hosts)
                    values (gen_random_uuid(), 'ENDED', 'python', 500, 512, 600, 3600, 'w1', 256, 64, 'OFF', '{}')""");

            jdbc.execute(migrations.get(8).getContentAsString(StandardCharsets.UTF_8));

            for (String table : List.of("jobs", "sessions")) {
                assertThat(jdbc.queryForMap("select a.name, t.created_by from " + table
                                + " t join accounts a on a.id = t.account_id"))
                        .as(table)
                        .containsExactly(entry("name", "legacy"), entry("created_by", null));
            }
            connection.rollback();
        }
    }

    @Test
    void aNewDatabaseHasNoLegacyAccount() {
        assertThat(accounts.findByName("legacy")).isEmpty();
    }

    /** V1 first. */
    private static List<Resource> migrations() throws Exception {
        List<Resource> migrations = Arrays.stream(
                        new PathMatchingResourcePatternResolver().getResources("classpath*:db/migration/V*.sql"))
                .sorted(Comparator.comparing(OwnerMigrationTests::version))
                .toList();
        assertThat(version(migrations.get(8))).isEqualTo(9);
        return migrations;
    }

    private static int version(Resource migration) {
        return Integer.parseInt(migration.getFilename().substring(1, migration.getFilename().indexOf("__")));
    }
}
