package hp.invlog.puker777.storage;

import java.util.Locale;

/**
 * Supported database backends.
 */
public enum Dialect {

    SQLITE,
    MYSQL;

    /**
     * Resolves a dialect from the {@code storage.type} config value.
     * Unknown values fall back to {@link #SQLITE}.
     */
    public static Dialect fromConfig(String raw) {
        if (raw == null) {
            return SQLITE;
        }
        switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "mysql":
            case "mariadb":
                return MYSQL;
            default:
                return SQLITE;
        }
    }

    public boolean isMySQL() {
        return this == MYSQL;
    }
}
