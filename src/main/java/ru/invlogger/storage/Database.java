package ru.invlogger.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.configuration.ConfigurationSection;

import java.io.File;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Connection pool and asynchronous query helpers backed by HikariCP.
 *
 * <p>Every method returning a {@link CompletableFuture} runs off the main server
 * thread. Callers that need the Bukkit API must schedule back onto it themselves.
 */
public final class Database implements AutoCloseable {

    /** Maps an open {@link Connection} to a result. */
    @FunctionalInterface
    public interface SqlFunction<T> {
        T apply(Connection connection) throws SQLException;
    }

    /** Binds the parameters of one batch row. */
    @FunctionalInterface
    public interface SqlStatementConsumer {
        void accept(PreparedStatement statement) throws SQLException;
    }

    private final Logger log;
    private final Dialect dialect;
    private final HikariDataSource dataSource;
    private final ExecutorService executor;

    private Database(Logger log, Dialect dialect, HikariDataSource dataSource, ExecutorService executor) {
        this.log = log;
        this.dialect = dialect;
        this.dataSource = dataSource;
        this.executor = executor;
    }

    /**
     * Builds a pool from the {@code storage} section of config.yml.
     *
     * @param dataFolder plugin data folder, used to place the SQLite file
     */
    public static Database create(ConfigurationSection section, File dataFolder, Logger log) {
        Dialect dialect = Dialect.fromConfig(section != null ? section.getString("type") : null);

        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("InvLogger-pool");
        hikari.setConnectionTimeout(TimeUnit.SECONDS.toMillis(10));

        if (dialect.isMySQL()) {
            String host = section.getString("mysql.host", "localhost");
            int port = section.getInt("mysql.port", 3306);
            String database = section.getString("mysql.database", "invlogger");
            String parameters = section.getString("mysql.parameters",
                    "useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8");

            hikari.setJdbcUrl("jdbc:mysql://" + host + ":" + port + "/" + database + "?" + parameters);
            hikari.setUsername(section.getString("mysql.username", "root"));
            hikari.setPassword(section.getString("mysql.password", ""));
            hikari.setMaximumPoolSize(section.getInt("mysql.pool-size", 10));
        } else {
            String fileName = section != null ? section.getString("sqlite.file", "invlogger.db") : "invlogger.db";
            File file = new File(dataFolder, fileName);
            File parent = file.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                log.warning("Could not create the directory for the SQLite database: " + parent);
            }
            hikari.setJdbcUrl("jdbc:sqlite:" + file.getAbsolutePath());
            hikari.setMaximumPoolSize(1);
        }

        AtomicInteger counter = new AtomicInteger();
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "InvLogger-db-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };

        ExecutorService executor = Executors.newFixedThreadPool(dialect.isMySQL() ? 2 : 1, factory);
        return new Database(log, dialect, new HikariDataSource(hikari), executor);
    }

    public Dialect getDialect() {
        return dialect;
    }

    public Connection getConnection() throws SQLException {
        return dataSource.getConnection();
    }

    /** Runs statements that produce no result set, such as DDL. */
    public CompletableFuture<Void> executeAsync(String... statements) {
        return CompletableFuture.runAsync(() -> {
            try (Connection connection = getConnection();
                 Statement statement = connection.createStatement()) {
                for (String sql : statements) {
                    if (sql != null && !sql.isEmpty()) {
                        statement.executeUpdate(sql);
                    }
                }
            } catch (SQLException ex) {
                throw new CompletionException(ex);
            }
        }, executor);
    }

    /**
     * Runs a read query off the main thread.
     *
     * @param fallback value returned when the query fails
     */
    public <T> CompletableFuture<T> queryAsync(String tag, T fallback, SqlFunction<T> function) {
        return CompletableFuture.supplyAsync(() -> {
            try (Connection connection = getConnection()) {
                return function.apply(connection);
            } catch (SQLException ex) {
                log.log(Level.WARNING, "Query failed [" + tag + "]: " + ex.getMessage(), ex);
                return fallback;
            }
        }, executor);
    }

    /** Runs a batch insert inside a single transaction. */
    public CompletableFuture<int[]> batchAsync(String tag, String sql, List<SqlStatementConsumer> binders) {
        return CompletableFuture.supplyAsync(() -> {
            Connection connection = null;
            try {
                connection = getConnection();
                connection.setAutoCommit(false);
                int[] result;
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    for (SqlStatementConsumer binder : binders) {
                        binder.accept(statement);
                        statement.addBatch();
                    }
                    result = statement.executeBatch();
                }
                connection.commit();
                return result;
            } catch (SQLException ex) {
                rollbackQuietly(connection);
                throw new CompletionException("Batch failed [" + tag + "]", ex);
            } finally {
                closeQuietly(connection);
            }
        }, executor);
    }

    private void rollbackQuietly(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.rollback();
        } catch (SQLException ignored) {
        }
    }

    private void closeQuietly(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            if (!connection.isClosed()) {
                connection.setAutoCommit(true);
            }
            connection.close();
        } catch (SQLException ignored) {
        }
    }

    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        dataSource.close();
    }
}
