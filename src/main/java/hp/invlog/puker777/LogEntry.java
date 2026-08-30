package hp.invlog.puker777;

import java.sql.Timestamp;

/**
 * One snapshot on its way to the database.
 *
 * <p>Immutable: a failed write is retried by creating a new instance through
 * {@link #withNextRetry()}, which keeps the queue free of data races.
 */
public final class LogEntry {

    private static final int MAX_RETRIES = 3;

    private final String playerUuid;
    private final String playerName;
    private final String eventType;
    private final Timestamp timestamp;
    private final String inventoryJson;
    private final String serverName;
    private final String world;
    private final double x;
    private final double y;
    private final double z;
    private final Integer expLevel;
    private final Float expProgress;
    private final int retryCount;

    public LogEntry(String playerUuid,
                    String playerName,
                    String eventType,
                    Timestamp timestamp,
                    String inventoryJson,
                    String serverName,
                    String world,
                    double x, double y, double z,
                    Integer expLevel,
                    Float expProgress) {
        this(playerUuid, playerName, eventType, timestamp,
             inventoryJson, serverName, world, x, y, z, expLevel, expProgress, 0);
    }

    private LogEntry(String playerUuid,
                     String playerName,
                     String eventType,
                     Timestamp timestamp,
                     String inventoryJson,
                     String serverName,
                     String world,
                     double x, double y, double z,
                     Integer expLevel,
                     Float expProgress,
                     int retryCount) {
        this.playerUuid   = playerUuid;
        this.playerName   = playerName;
        this.eventType    = eventType;
        this.timestamp    = timestamp;
        this.inventoryJson = inventoryJson;
        this.serverName   = serverName;
        this.world        = world;
        this.x            = x;
        this.y            = y;
        this.z            = z;
        this.expLevel     = expLevel;
        this.expProgress  = expProgress;
        this.retryCount   = retryCount;
    }

    public boolean canRetry() {
        return retryCount < MAX_RETRIES;
    }

    public LogEntry withNextRetry() {
        return new LogEntry(playerUuid, playerName, eventType, timestamp,
                inventoryJson, serverName, world, x, y, z,
                expLevel, expProgress, retryCount + 1);
    }

    public String getPlayerUuid()    { return playerUuid; }
    public String getPlayerName()    { return playerName; }
    public String getEventType()     { return eventType; }
    public Timestamp getTimestamp()  { return timestamp; }
    public String getInventoryJson() { return inventoryJson; }
    public String getServerName()    { return serverName; }
    public String getWorld()         { return world; }
    public double getX()             { return x; }
    public double getY()             { return y; }
    public double getZ()             { return z; }
    public Integer getExpLevel()     { return expLevel; }
    public Float getExpProgress()    { return expProgress; }
    public int getRetryCount()       { return retryCount; }
}
