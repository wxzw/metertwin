package io.metertwin.core.storage;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.Statement;
import java.util.concurrent.locks.ReentrantLock;

@Configuration
public class SqliteDatabaseInitializer {

    @Value("${metertwin.data-dir:./data}")
    private String dataDir;

    @Bean
    public ReentrantLock sqliteWriteLock() {
        return new ReentrantLock();
    }

    @Bean
    public DataSource dataSource() {
        Path dir = Paths.get(dataDir);
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to create data directory: " + dir, e);
        }
        Path dbFile = dir.resolve("metertwin.db");
        return createAndInitializeDataSource(dbFile);
    }

    @Bean
    public JdbcClient jdbcClient(DataSource dataSource) {
        return JdbcClient.create(dataSource);
    }

    public static SQLiteDataSource createAndInitializeDataSource(Path dbFile) {
        try {
            if (dbFile.getParent() != null) {
                Files.createDirectories(dbFile.getParent());
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to create SQLite parent directory: " + dbFile, e);
        }
        SQLiteConfig config = new SQLiteConfig();
        config.setJournalMode(SQLiteConfig.JournalMode.WAL);
        config.setSynchronous(SQLiteConfig.SynchronousMode.NORMAL);
        config.enforceForeignKeys(true);
        config.setBusyTimeout(5000);

        SQLiteDataSource ds = new SQLiteDataSource(config);
        ds.setUrl("jdbc:sqlite:" + dbFile.toAbsolutePath());

        try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA journal_mode = WAL");
            stmt.execute("PRAGMA synchronous = NORMAL");
            stmt.execute("PRAGMA foreign_keys = ON");
            stmt.execute("PRAGMA busy_timeout = 5000");

            String schema = loadSchemaSql();
            for (String rawStatement : schema.split(";")) {
                String sql = stripComments(rawStatement).trim();
                if (!sql.isEmpty()) {
                    stmt.execute(sql);
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to initialize SQLite database at " + dbFile, e);
        }
        return ds;
    }

    private static String loadSchemaSql() throws IOException {
        ClassPathResource res = new ClassPathResource("db/schema.sql");
        try (InputStream in = res.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String stripComments(String sql) {
        StringBuilder out = new StringBuilder();
        for (String line : sql.split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.startsWith("--")) {
                out.append(line).append('\n');
            }
        }
        return out.toString();
    }
}
