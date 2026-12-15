package org.openphc.cce.edge.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The edge's own migrations in {@code db/edge} (C-4): the matcher's V1 to V8, with the protocol
 * service's tables at the top of V1.
 */
@Testcontainers
class EdgeMigrationsIT {

    private static final Path EDGE_MIGRATIONS = Path.of("src/main/resources/db/edge");
    private static final Path LIBS = Path.of("libs");
    private static final String SOURCE = "-- Source: ";
    private static final String END_OF_HEADER = "-- cce-edge: end of header";

    /** Every table of cce-edge-service.md section 5 that V1 to V8 create. The sygnal_* tables come with V9. */
    private static final Set<String> SECTION_5_TABLES = Set.of(
            "protocol_definition", "action_definition", "trigger_index",
            "matcher_event_log", "protocol_instance", "step_instance", "step_sla_state_transition",
            "deviation", "protocol_instance_history", "step_instance_history",
            "step_group_instance", "facility", "intelligence_event_log");

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    @Test
    void migratesAnEmptyDatabaseToTheSection5Tables() throws SQLException {
        Flyway flyway = Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/edge")
                // V5 runs CREATE INDEX CONCURRENTLY, which PostgreSQL refuses inside a transaction,
                // and which waits for every open transaction to end. Flyway's transactional lock
                // would be one of them, so V5 would wait forever.
                .mixed(true)
                .configuration(Map.of("flyway.postgresql.transactional.lock", "false"))
                .load();

        MigrateResult result = flyway.migrate();

        assertThat(result.success).isTrue();
        assertThat(Arrays.stream(flyway.info().applied()).map(MigrationInfo::getVersion).map(Object::toString))
                .containsExactly("1", "2", "3", "4", "5", "6", "7", "8");

        try (Connection db = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            Set<String> tables = strings(db, """
                    SELECT table_name FROM information_schema.tables
                    WHERE table_schema = 'public' AND table_name <> 'flyway_schema_history'""");
            assertThat(tables).containsExactlyInAnyOrderElementsOf(SECTION_5_TABLES);

            // The protocol DDL comes first, so the matcher's reference to it resolves.
            assertThat(strings(db, """
                    SELECT conname FROM pg_constraint
                    WHERE confrelid = 'protocol_definition'::regclass AND contype = 'f'"""))
                    .contains("protocol_instance_protocol_definition_id_fkey",
                            "trigger_index_protocol_definition_id_fkey");

            // V5 ran outside a transaction and left a valid index.
            assertThat(strings(db, """
                    SELECT c.relname FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
                    WHERE c.relname = 'idx_sslt_due_order' AND i.indisvalid"""))
                    .containsExactly("idx_sslt_due_order");
        }

        assertThat(flyway.migrate().migrationsExecuted).isZero();
    }

    /**
     * Rule 5 of the plan: copied code shows its origin, and only the header is new. Each file's
     * {@code -- Source:} lines name the files in libs/ it was copied from, in order.
     */
    @Test
    void eachMigrationIsItsSourcesWithAHeader() throws IOException {
        List<Path> migrations;
        try (Stream<Path> files = Files.list(EDGE_MIGRATIONS)) {
            migrations = files.sorted().toList();
        }
        assertThat(migrations).extracting(p -> p.getFileName().toString()).containsExactly(
                "V1__initial_schema.sql",
                "V2__upgrade_from_monolith_schema.sql",
                "V3__met_condition_reached.sql",
                "V4__optional_steps_have_no_schedule.sql",
                "V5__sla_due_order_index.sql",
                "V6__history_ids_by_sequence_block.sql",
                "V7__met_at_the_due_date.sql",
                "V8__step_groups.sql");

        for (Path migration : migrations) {
            String text = Files.readString(migration);
            int end = text.indexOf(END_OF_HEADER + "\n\n");
            assertThat(end).as("%s has a cce-edge header", migration).isPositive();
            String header = text.substring(0, end);
            String body = text.substring(end + END_OF_HEADER.length() + 2);

            List<String> sources = new ArrayList<>();
            for (String line : header.lines().filter(l -> l.startsWith(SOURCE)).toList()) {
                // -- Source: <repository> <commit> <path>
                String[] parts = line.substring(SOURCE.length()).split(" ");
                assertThat(parts).as(line).hasSize(3);
                sources.add(Files.readString(LIBS.resolve(parts[0]).resolve(parts[2])));
            }
            assertThat(sources).as("%s names its sources", migration).isNotEmpty();
            assertThat(body).as("%s is its sources unchanged", migration).isEqualTo(String.join("\n", sources));
            assertThat(header.lines()).as("%s header", migration).allMatch(l -> l.startsWith("-- "));
        }
    }

    private static Set<String> strings(Connection db, String sql) throws SQLException {
        Set<String> values = new TreeSet<>();
        try (Statement statement = db.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                values.add(rows.getString(1));
            }
        }
        return values;
    }
}
