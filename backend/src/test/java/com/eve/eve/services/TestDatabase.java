package com.eve.eve.services;

import org.flywaydb.core.Flyway;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Connection settings for the raw-JDBC integration tests, resolved the same way as
 * src/test/resources/application.properties: environment variables first (CI), then the
 * gitignored deployment/.env (local), so no password lives in the repository.
 */
final class TestDatabase {

    private static final Path LOCAL_ENV_FILE = Path.of("..", "deployment", ".env");
    private static final Properties LOCAL_ENV = loadLocalEnv();

    private TestDatabase() {
    }

    static String url() {
        return value("TEST_DB_URL", "jdbc:postgresql://localhost:5432/eve_db_test");
    }

    static String username() {
        return value("DB_USERNAME", "postgres");
    }

    static String password() {
        String password = value("DB_PASSWORD", null);
        if (password == null) {
            throw new IllegalStateException(
                    "DB_PASSWORD is not set: export it or copy deployment/.env.example to deployment/.env");
        }
        return password;
    }

    /**
     * Brings the test database up to the latest Flyway migration, for tests that write rows over
     * raw JDBC before any Spring context (which would run the migrations) has started.
     */
    static void migrate() {
        Flyway.configure().dataSource(url(), username(), password()).load().migrate();
    }

    private static String value(String key, String fallback) {
        String fromEnv = System.getenv(key);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv;
        }
        return LOCAL_ENV.getProperty(key, fallback);
    }

    private static Properties loadLocalEnv() {
        Properties properties = new Properties();
        if (Files.isRegularFile(LOCAL_ENV_FILE)) {
            try (Reader reader = Files.newBufferedReader(LOCAL_ENV_FILE)) {
                properties.load(reader);
            } catch (IOException e) {
                throw new IllegalStateException("Cannot read " + LOCAL_ENV_FILE.toAbsolutePath(), e);
            }
        }
        return properties;
    }
}
