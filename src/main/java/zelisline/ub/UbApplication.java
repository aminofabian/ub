package zelisline.ub;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

import zelisline.ub.integrations.backup.config.BackupProperties;
import zelisline.ub.platform.media.CloudinaryProperties;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties({CloudinaryProperties.class, BackupProperties.class})
public class UbApplication {

    public static void main(String[] args) {
        // Every time is stored and read as UTC. JPA is already pinned (hibernate.jdbc.time_zone=UTC),
        // but plain JDBC (JdbcTemplate: sales intelligence, payment split, live activity) uses the JVM
        // default zone. The cloud container is UTC; a desktop till inherits the PC's Windows zone, so a
        // PC set to the wrong zone shifted those reads by hours (payment split covering yesterday,
        // sale times in the future shown as "now"). Business dates still use the shop's own zone.
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
        SpringApplication.run(UbApplication.class, args);
    }
}
