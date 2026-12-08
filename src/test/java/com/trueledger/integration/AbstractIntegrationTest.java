package com.trueledger.integration;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * Base class for integration tests that need a real PostgreSQL 18.
 *
 * <p>Singleton container pattern: the container is started once per JVM (in the static
 * initialiser) and shared by every subclass. Testcontainers' Ryuk sidecar removes it when
 * the JVM exits. Spring also caches the application context between test classes that use
 * the same configuration, so Flyway migrates only once per run.
 *
 * <p>The container runs the same {@code docker/postgres/init/01-roles.sh} that docker-compose
 * will use, so tests exercise the real two-role setup:
 * <ul>
 *   <li>Flyway migrates as {@code trueledger_owner};</li>
 *   <li>the application (and its {@code DataSource}) connects as {@code trueledger_app}.</li>
 * </ul>
 * {@code @ServiceConnection} is not used because it wires a single user for both.
 */
@SpringBootTest
public abstract class AbstractIntegrationTest {

    protected static final String OWNER_USER = "trueledger_owner";
    protected static final String APP_USER = "trueledger_app";
    // Test-only throwaway passwords for a container that lives for one test run.
    private static final String OWNER_PASSWORD = "owner-test-pw";
    private static final String APP_PASSWORD = "app-test-pw";

    protected static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:18"))
                    .withDatabaseName("trueledger")
                    .withEnv("TRUELEDGER_OWNER_PASSWORD", OWNER_PASSWORD)
                    .withEnv("TRUELEDGER_APP_PASSWORD", APP_PASSWORD)
                    .withCopyFileToContainer(
                            MountableFile.forHostPath(Path.of("docker/postgres/init/01-roles.sh"), 0755),
                            "/docker-entrypoint-initdb.d/01-roles.sh");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registerDatabase(registry, POSTGRES.getJdbcUrl());
    }

    /**
     * Points the app (as trueledger_app) and Flyway (as trueledger_owner) at a database in the
     * shared container. Also used by tests that need their own database (ReconciliationIT); those
     * must NOT extend this class: Spring runs a superclass's @DynamicPropertySource after the
     * subclass's, so the superclass URL would silently win (verified).
     */
    static void registerDatabase(DynamicPropertyRegistry registry, String jdbcUrl) {
        registry.add("spring.datasource.url", () -> jdbcUrl);
        registry.add("spring.datasource.username", () -> APP_USER);
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
        registry.add("spring.flyway.user", () -> OWNER_USER);
        registry.add("spring.flyway.password", () -> OWNER_PASSWORD);
    }

    /** A raw JDBC connection as the schema owner, for tests that must bypass the app role. */
    protected static Connection ownerConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), OWNER_USER, OWNER_PASSWORD);
    }

    /** A raw JDBC connection as the application role, for explicit commit/rollback control. */
    protected static Connection appConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), APP_USER, APP_PASSWORD);
    }
}
