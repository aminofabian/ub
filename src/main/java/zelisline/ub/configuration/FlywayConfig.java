package zelisline.ub.configuration;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Locale;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Flyway migration strategy.
 *
 * <p>It deliberately never repairs the schema history on startup. Flyway's
 * {@code repair()} realigns checksums, so running it automatically would make an
 * edited applied migration look current and silently hide schema drift. A failed
 * migration blocks the next boot until an operator repairs the history as an
 * explicit, audited action (see {@code docs/ops/DATABASE_MIGRATIONS.md}).
 */
@Configuration
public class FlywayConfig {

    private static final Logger log = LoggerFactory.getLogger(FlywayConfig.class);

    @Bean
    public FlywayMigrationStrategy migrateWithoutAutoRepair() {
        return flyway -> {
            requireTriggerPrivilegeBeforeFreshInstall(flyway);
            warnOnCollationMismatch(flyway);
            flyway.migrate();
        };
    }

    /**
     * V1 and V2 create triggers. On MySQL with binary logging enabled, that needs
     * SUPER unless {@code log_bin_trust_function_creators=1}. Managed databases
     * commonly give the application only database-scoped privileges, so a fresh
     * install would otherwise create three tables and then fail with error 1419.
     *
     * <p>Only fresh installs (where V1 or V2 is still pending) are stopped here.
     * Existing databases applying an ordinary migration are unaffected. MariaDB
     * and servers without binary logging are not affected. If the privilege
     * cannot be inspected (for example H2), the normal Flyway error remains.
     */
    private static void requireTriggerPrivilegeBeforeFreshInstall(Flyway flyway) {
        try {
            MigrationInfo[] pending = flyway.info().pending();
            if (pending.length == 0 || !containsInitialTriggerMigration(pending)) {
                return;
            }
            DataSource dataSource = flyway.getConfiguration().getDataSource();
            if (dataSource == null) {
                return;
            }
            try (Connection connection = dataSource.getConnection();
                 Statement statement = connection.createStatement()) {
                try (ResultSet rs = statement.executeQuery(
                        "SELECT VERSION(), @@log_bin, @@log_bin_trust_function_creators")) {
                    if (!rs.next()) {
                        return;
                    }
                    String version = rs.getString(1);
                    if (version == null || version.toLowerCase(Locale.ROOT).contains("mariadb")) {
                        return;
                    }
                    // Binary logging off: CREATE TRIGGER needs only TRIGGER privilege.
                    if (rs.getInt(2) == 0 || rs.getInt(3) != 0) {
                        return;
                    }
                }
                if (currentUserHasSuper(statement)) {
                    return;
                }
                throw new IllegalStateException(
                        "Fresh database install cannot start: MySQL binary logging is on, "
                                + "log_bin_trust_function_creators=0 and this account has no SUPER. "
                                + "V1/V2 create triggers and would fail with ERROR 1419 after creating "
                                + "tables. Set log_bin_trust_function_creators=1 on the database "
                                + "(preferred) or run the migration with a SUPER account; see "
                                + "docs/ops/DATABASE_MIGRATIONS.md.");
            }
        } catch (java.sql.SQLException ex) {
            // H2/test databases and unusual metadata permissions: let the actual
            // migration report its own error rather than masking it here.
            log.debug("Trigger privilege preflight skipped: {}", ex.getMessage());
        }
    }

    private static boolean containsInitialTriggerMigration(MigrationInfo[] pending) {
        for (MigrationInfo info : pending) {
            String script = info.getScript();
            if (script != null && (script.startsWith("V1__") || script.startsWith("V2__"))) {
                return true;
            }
        }
        return false;
    }

    private static boolean currentUserHasSuper(Statement statement) throws java.sql.SQLException {
        try (ResultSet rs = statement.executeQuery("SHOW GRANTS FOR CURRENT_USER()")) {
            while (rs.next()) {
                String grant = rs.getString(1);
                if (grant == null) {
                    continue;
                }
                String upper = grant.toUpperCase(Locale.ROOT);
                if (upper.contains("GRANT ALL PRIVILEGES ON *.*") || upper.contains(" SUPER")) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Turns a cryptic mid-chain failure into a named cause.
     *
     * <p>No migration specifies {@code COLLATE} or {@code CHARACTER SET}, so every
     * column inherits the <em>database's</em> default collation. V123 then compares
     * those columns against a session variable, and MySQL refuses to mix an implicit
     * column collation with an implicit connection collation (error 1267). On a fresh
     * MySQL 8/9 the server default is {@code utf8mb4_0900_ai_ci}, so this only bites
     * when the database was deliberately created with a different collation — for
     * example {@code CREATE DATABASE ub ... COLLATE utf8mb4_unicode_ci}.
     *
     * <p>The remedy is not to hard-code a collation: pinning a value here would break
     * the perfectly good database that was created with the server default. So the
     * check is diagnostic and states both options.
     *
     * <p>It speaks only when there is something to migrate (a healthy or
     * already-migrated database stays quiet), and it must never throw — a diagnostic
     * that can block a boot is worse than the error it describes.
     */
    private static void warnOnCollationMismatch(Flyway flyway) {
        try {
            if (flyway.info().pending().length == 0) {
                return;
            }
            DataSource dataSource = flyway.getConfiguration().getDataSource();
            if (dataSource == null) {
                return;
            }
            try (Connection connection = dataSource.getConnection();
                 Statement statement = connection.createStatement()) {
                String connectionCollation = single(statement, "SELECT @@collation_connection");
                String schemaCollation = single(statement,
                        "SELECT DEFAULT_COLLATION_NAME FROM information_schema.SCHEMATA "
                                + "WHERE SCHEMA_NAME = DATABASE()");
                if (connectionCollation == null
                        || schemaCollation == null
                        || connectionCollation.equals(schemaCollation)) {
                    return;
                }
                log.warn("Database collation mismatch — migrations are likely to fail. "
                                + "This schema defaults to '{}' but the JDBC connection collation is '{}'. "
                                + "Migrations add columns with no explicit COLLATE, so they inherit '{}', "
                                + "and V123 compares such a column against a session variable, which MySQL "
                                + "rejects with error 1267 part-way through. Either recreate the database "
                                + "with the server default collation, or append ?connectionCollation={} "
                                + "to spring.datasource.url so the connection matches the schema.",
                        schemaCollation, connectionCollation, schemaCollation, schemaCollation);
            }
        } catch (Exception ex) {
            // Includes engines without information_schema.SCHEMATA (e.g. H2 in tests).
            log.debug("Collation preflight skipped: {}", ex.getMessage());
        }
    }

    private static String single(Statement statement, String sql) throws java.sql.SQLException {
        try (ResultSet rs = statement.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }
}
