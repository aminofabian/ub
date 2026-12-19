package zelisline.ub.configuration;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.configuration.Configuration;
import org.junit.jupiter.api.Test;

class FlywayConfigTest {

    private static Flyway flywayWithPending(MigrationInfo... pending) {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService info = mock(MigrationInfoService.class);
        when(flyway.info()).thenReturn(info);
        when(info.pending()).thenReturn(pending);
        return flyway;
    }

    @Test
    void migrateNeverRepairsTheHistory() {
        Flyway flyway = flywayWithPending();

        new FlywayConfig().migrateWithoutAutoRepair().migrate(flyway);

        verify(flyway).migrate();
        verify(flyway, never()).repair();
    }

    @Test
    void freshMysqlInstallFailsBeforeMigrateWithoutTriggerPrivilege() throws Exception {
        MigrationInfo initial = mock(MigrationInfo.class);
        when(initial.getScript()).thenReturn("V1__tenancy_core.sql");
        Flyway flyway = flywayWithPending(initial);
        Configuration configuration = mock(Configuration.class);
        when(flyway.getConfiguration()).thenReturn(configuration);

        DataSource dataSource = mock(DataSource.class);
        when(configuration.getDataSource()).thenReturn(dataSource);
        Connection connection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(connection);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);

        ResultSet server = mock(ResultSet.class);
        when(server.next()).thenReturn(true);
        when(server.getString(1)).thenReturn("8.4.3");
        when(server.getInt(2)).thenReturn(1);
        when(server.getInt(3)).thenReturn(0);

        ResultSet grants = mock(ResultSet.class);
        when(grants.next()).thenReturn(true, false);
        when(grants.getString(1)).thenReturn("GRANT SELECT, INSERT ON `ub`.* TO `app`@`%`");

        when(statement.executeQuery(anyString())).thenReturn(server, grants);

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> new FlywayConfig().migrateWithoutAutoRepair().migrate(flyway));

        assertTrue(failure.getMessage().contains("log_bin_trust_function_creators"));
        verify(flyway, never()).migrate();
    }
}
