package hp.invlog.puker777.storage;

/**
 * DDL for the {@code inventory_logs} table in both supported dialects.
 */
public final class Schema {

    public static final String TABLE = "inventory_logs";

    private Schema() {
    }

    /** Statements that create the table and its indexes, in execution order. */
    public static String[] create(Dialect dialect) {
        if (dialect.isMySQL()) {
            return new String[]{
                    "CREATE TABLE IF NOT EXISTS " + TABLE + " ("
                            + "  id             BIGINT AUTO_INCREMENT PRIMARY KEY,"
                            + "  player_uuid    VARCHAR(36)  NOT NULL,"
                            + "  player_name    VARCHAR(32)  NOT NULL,"
                            + "  event_type     VARCHAR(16)  NOT NULL,"
                            + "  timestamp      DATETIME(3)  NOT NULL,"
                            + "  inventory_json LONGTEXT     NOT NULL,"
                            + "  server_name    VARCHAR(64)  NOT NULL,"
                            + "  world          VARCHAR(64),"
                            + "  x DOUBLE, y DOUBLE, z DOUBLE,"
                            + "  exp_level      INT          NULL,"
                            + "  exp_progress   FLOAT        NULL,"
                            + "  INDEX idx_player_time (player_uuid, timestamp),"
                            + "  INDEX idx_player_name_time (player_name, timestamp DESC),"
                            + "  INDEX idx_timestamp (timestamp)"
                            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci"
            };
        }

        return new String[]{
                "CREATE TABLE IF NOT EXISTS " + TABLE + " ("
                        + "  id             INTEGER PRIMARY KEY AUTOINCREMENT,"
                        + "  player_uuid    TEXT    NOT NULL,"
                        + "  player_name    TEXT    NOT NULL,"
                        + "  event_type     TEXT    NOT NULL,"
                        + "  timestamp      INTEGER NOT NULL,"
                        + "  inventory_json TEXT    NOT NULL,"
                        + "  server_name    TEXT    NOT NULL,"
                        + "  world          TEXT,"
                        + "  x REAL, y REAL, z REAL,"
                        + "  exp_level      INTEGER,"
                        + "  exp_progress   REAL"
                        + ")",
                "CREATE INDEX IF NOT EXISTS idx_player_time ON " + TABLE + " (player_uuid, timestamp)",
                "CREATE INDEX IF NOT EXISTS idx_player_name_time ON " + TABLE + " (player_name, timestamp DESC)",
                "CREATE INDEX IF NOT EXISTS idx_timestamp ON " + TABLE + " (timestamp)"
        };
    }

    public static String insert() {
        return "INSERT INTO " + TABLE + " ("
                + "player_uuid, player_name, event_type, timestamp, inventory_json, "
                + "server_name, world, x, y, z, exp_level, exp_progress) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    }

    public static String selectHistory() {
        return "SELECT event_type, timestamp, inventory_json, server_name, world, x, y, z, "
                + "exp_level, exp_progress FROM " + TABLE + " "
                + "WHERE player_name = ? ORDER BY timestamp DESC LIMIT ?";
    }

    /**
     * Deletes a bounded slice of rows older than a cutoff.
     * The subquery form is used because SQLite does not support DELETE with LIMIT.
     */
    public static String purgeBatch() {
        return "DELETE FROM " + TABLE + " WHERE id IN ("
                + "SELECT id FROM " + TABLE + " WHERE timestamp < ? LIMIT ?)";
    }

    /** Deletes a bounded slice of any rows, used by the wipe command. */
    public static String wipeBatch() {
        return "DELETE FROM " + TABLE + " WHERE id IN (SELECT id FROM " + TABLE + " LIMIT ?)";
    }
}
