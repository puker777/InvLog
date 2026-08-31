package hp.invlog.puker777;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import hp.invlog.puker777.storage.Database;
import hp.invlog.puker777.storage.Schema;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Records player inventory snapshots and lets administrators browse and restore them.
 */
public final class Main extends JavaPlugin {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private static final int BATCH_LIMIT = 5000;
    private static final int FAILED_LOG_LINES = 1000;
    private static final int IMPORT_BATCH_SIZE = 100;

    private final ConcurrentLinkedQueue<LogEntry> logQueue = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<LogEntry> postWipeQueue = new ConcurrentLinkedQueue<>();
    private final Set<BukkitTask> pendingJoinTasks = ConcurrentHashMap.newKeySet();

    private final PluginStateManager stateManager = new PluginStateManager();
    private final ReentrantLock queueLock = new ReentrantLock();
    private final ReentrantLock fileLock = new ReentrantLock();
    private final Map<String, Long> wipeConfirmations = new ConcurrentHashMap<>();

    private Database database;
    private Messages messages;
    private InventoryHistoryGUI historyGUI;
    private BukkitTask workerTask;
    private String serverName;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        saveResource("messages_en.yml", false);
        messages = new Messages(this);
        InventorySerializer.setMessages(messages);
        reloadConfigValues();

        try {
            database = Database.create(getConfig().getConfigurationSection("storage"), getDataFolder(), getLogger());
        } catch (Throwable t) {
            getLogger().severe(messages.get("console.storage-failed", "error", t.getMessage()));
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        database.executeAsync(Schema.create(database.getDialect()))
                .thenRun(() -> {
                    getLogger().info(messages.get("console.storage-ready", "dialect", database.getDialect()));
                    importFailedLogs();
                    scheduleRetentionPurge();
                })
                .exceptionally(ex -> {
                    getLogger().severe(messages.get("console.table-failed", "error", ex.getMessage()));
                    return null;
                });

        historyGUI = new InventoryHistoryGUI(this, database);
        getServer().getPluginManager().registerEvents(new EventListener(this), this);
        getServer().getPluginManager().registerEvents(historyGUI, this);

        unregisterNamespacedAlias("invlog");
        startAsyncWorker();
        getLogger().info(messages.get("console.enabled", "server", serverName));
    }

    @Override
    public void onDisable() {
        cancelPendingTasks();

        if (workerTask != null) {
            workerTask.cancel();
            workerTask = null;
        }

        flushOnShutdown();

        if (database != null) {
            database.close();
        }
        getLogger().info(messages.get("console.disabled"));
    }

    public Messages getMessages() {
        return messages;
    }

    public PluginStateManager getStateManager() {
        return stateManager;
    }

    public String getServerName() {
        return serverName;
    }

    public int getHistoryLimit() {
        return Math.max(1, getConfig().getInt("history-limit", 200));
    }

    /**
     * Removes the automatic {@code <plugin>:<command>} alias that Bukkit registers
     * alongside the command itself. It cannot be disabled through plugin.yml.
     */
    private void unregisterNamespacedAlias(String command) {
        String alias = getDescription().getName().toLowerCase(Locale.ROOT) + ":" + command;
        try {
            java.lang.reflect.Field mapField =
                    getServer().getPluginManager().getClass().getDeclaredField("commandMap");
            mapField.setAccessible(true);
            org.bukkit.command.SimpleCommandMap commandMap =
                    (org.bukkit.command.SimpleCommandMap) mapField.get(getServer().getPluginManager());

            java.lang.reflect.Field knownField =
                    org.bukkit.command.SimpleCommandMap.class.getDeclaredField("knownCommands");
            knownField.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<String, org.bukkit.command.Command> known =
                    (Map<String, org.bukkit.command.Command>) knownField.get(commandMap);

            known.remove(alias);
        } catch (Throwable t) {
            getLogger().fine("Could not remove the alias " + alias + ": " + t);
        }
    }

    public void trackJoinTask(BukkitTask task) {
        pendingJoinTasks.add(task);
    }

    public void untrackJoinTask(BukkitTask task) {
        if (task != null) {
            pendingJoinTasks.remove(task);
        }
    }

    public void cancelPendingTasks() {
        pendingJoinTasks.forEach(BukkitTask::cancel);
        pendingJoinTasks.clear();
    }

    public void queueLogEntry(LogEntry entry) {
        queueLock.lock();
        try {
            if (stateManager.isWiping()) {
                postWipeQueue.offer(entry);
            } else {
                logQueue.offer(entry);
            }
        } finally {
            queueLock.unlock();
        }
    }

    private void reloadConfigValues() {
        resolveServerName();
        if (messages != null) {
            messages.reload();
        }
    }

    private void resolveServerName() {
        String fromConfig = getConfig().getString("server-name");
        if (fromConfig != null && !fromConfig.isEmpty()) {
            this.serverName = normalizeServerName(fromConfig);
            return;
        }

        String fromEnv = System.getenv("INVLOG_SERVER_NAME");
        if (fromEnv != null && !fromEnv.isEmpty()) {
            this.serverName = normalizeServerName(fromEnv);
            return;
        }

        File propertiesFile = new File(Bukkit.getWorldContainer(), "server.properties");
        if (propertiesFile.exists()) {
            try (java.io.FileReader reader = new java.io.FileReader(propertiesFile)) {
                Properties properties = new Properties();
                properties.load(reader);
                String name = properties.getProperty("server-name");
                if (name != null && !name.isEmpty() && !name.equalsIgnoreCase("Unknown Server")) {
                    this.serverName = normalizeServerName(name);
                    return;
                }
            } catch (Exception ex) {
                getLogger().warning(messages.get("console.properties-failed", "error", ex.getMessage()));
            }
        }

        try {
            String directory = new File(".").getCanonicalFile().getName();
            if (!directory.isEmpty()) {
                String normalized = normalizeServerName(directory);
                if (!normalized.equals("plugins") && !normalized.equals("server")) {
                    this.serverName = normalized;
                    return;
                }
            }
        } catch (Exception ignored) {
        }

        this.serverName = "server";
    }

    private String normalizeServerName(String name) {
        String normalized = name.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9-_]", "-")
                .replaceAll("-+", "-")
                .replaceAll("_+", "_");
        if (normalized.startsWith("-") || normalized.startsWith("_")) {
            normalized = normalized.substring(1);
        }
        if (normalized.endsWith("-") || normalized.endsWith("_")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.isEmpty() ? "server" : normalized;
    }

    private void startAsyncWorker() {
        workerTask = getServer().getScheduler().runTaskTimerAsynchronously(this, this::scheduleBatchFlush, 20L, 20L);
    }

    private void scheduleBatchFlush() {
        if (stateManager.isWiping() || logQueue.isEmpty()) {
            return;
        }
        if (!stateManager.setBatchRunning(false, true)) {
            return;
        }

        List<LogEntry> batch = drainQueue();
        if (batch.isEmpty()) {
            stateManager.setBatchRunning(false);
            return;
        }

        try {
            database.batchAsync("insert", Schema.insert(), buildBinders(batch))
                    .thenAccept(results -> stateManager.setBatchRunning(false))
                    .exceptionally(ex -> {
                        getLogger().severe(messages.get("console.batch-failed", "error", ex.getMessage()));
                        requeueFailed(batch);
                        stateManager.setBatchRunning(false);
                        return null;
                    });
        } catch (Throwable t) {
            getLogger().severe(messages.get("console.batch-failed", "error", t.getMessage()));
            requeueFailed(batch);
            stateManager.setBatchRunning(false);
        }
    }

    private List<LogEntry> drainQueue() {
        List<LogEntry> batch = new ArrayList<>(64);
        LogEntry entry;
        while ((entry = logQueue.poll()) != null) {
            batch.add(entry);
        }
        return batch;
    }

    private List<Database.SqlStatementConsumer> buildBinders(List<LogEntry> batch) {
        List<Database.SqlStatementConsumer> binders = new ArrayList<>(batch.size());
        for (LogEntry entry : batch) {
            binders.add(statement -> bind(statement, entry));
        }
        return binders;
    }

    private static void bind(PreparedStatement statement, LogEntry entry) throws SQLException {
        statement.setString(1, entry.getPlayerUuid());
        statement.setString(2, entry.getPlayerName());
        statement.setString(3, entry.getEventType());
        statement.setTimestamp(4, entry.getTimestamp());
        statement.setString(5, entry.getInventoryJson());
        statement.setString(6, entry.getServerName());
        statement.setString(7, entry.getWorld());
        statement.setDouble(8, entry.getX());
        statement.setDouble(9, entry.getY());
        statement.setDouble(10, entry.getZ());

        Integer level = entry.getExpLevel();
        Float progress = entry.getExpProgress();
        if (level == null || progress == null) {
            statement.setNull(11, Types.INTEGER);
            statement.setNull(12, Types.FLOAT);
        } else {
            statement.setInt(11, level);
            statement.setFloat(12, progress);
        }
    }

    private void requeueFailed(List<LogEntry> failed) {
        int requeued = 0;
        for (LogEntry entry : failed) {
            if (entry.canRetry()) {
                logQueue.offer(entry.withNextRetry());
                requeued++;
            } else {
                saveFailedLog(entry);
            }
        }
        if (requeued > 0) {
            getLogger().info(messages.get("console.requeued", "count", requeued, "total", failed.size()));
        }
    }

    private void saveFailedLog(LogEntry entry) {
        fileLock.lock();
        try {
            if (!getDataFolder().exists() && !getDataFolder().mkdirs()) {
                return;
            }
            File file = new File(getDataFolder(), "failed_logs.json");
            List<String> lines = new ArrayList<>();
            if (file.exists()) {
                lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
            }

            lines.add(GSON.toJson(entry));
            if (lines.size() > FAILED_LOG_LINES) {
                lines = new ArrayList<>(lines.subList(lines.size() - FAILED_LOG_LINES, lines.size()));
            }
            Files.write(file.toPath(), lines, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            getLogger().severe(messages.get("console.failed-log-write", "error", ex.getMessage()));
        } finally {
            fileLock.unlock();
        }
    }

    private void importFailedLogs() {
        File file = new File(getDataFolder(), "failed_logs.json");
        if (!file.exists()) {
            return;
        }

        getLogger().info(messages.get("console.import-start"));

        fileLock.lock();
        List<LogEntry> pending = new ArrayList<>();
        try {
            Path path = file.toPath();
            for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                if (line.trim().isEmpty()) {
                    continue;
                }
                try {
                    LogEntry entry = GSON.fromJson(line, LogEntry.class);
                    if (entry != null) {
                        pending.add(entry);
                    }
                } catch (Exception ex) {
                    getLogger().warning(messages.get("console.failed-log-corrupted", "error", ex.getMessage()));
                }
            }
        } catch (Exception ex) {
            getLogger().severe(messages.get("console.failed-log-read", "error", ex.getMessage()));
            return;
        } finally {
            fileLock.unlock();
        }

        if (pending.isEmpty()) {
            file.delete();
            return;
        }
        importInBatches(pending, file);
    }

    private void importInBatches(List<LogEntry> entries, File file) {
        List<LogEntry> slice = entries.subList(0, Math.min(IMPORT_BATCH_SIZE, entries.size()));

        database.batchAsync("import", Schema.insert(), buildBinders(slice))
                .thenRun(() -> {
                    getLogger().info(messages.get("console.import-progress", "count", slice.size()));
                    List<LogEntry> remaining = new ArrayList<>(entries.subList(slice.size(), entries.size()));
                    if (!remaining.isEmpty()) {
                        importInBatches(remaining, file);
                    } else {
                        file.delete();
                        getLogger().info(messages.get("console.import-done"));
                    }
                })
                .exceptionally(ex -> {
                    getLogger().warning(messages.get("console.import-failed"));
                    return null;
                });
    }

    private void scheduleRetentionPurge() {
        long days = getConfig().getLong("purge-older-than-days", 30L);
        if (days <= 0) {
            getLogger().info(messages.get("console.purge-disabled"));
            return;
        }

        long periodTicks = 20L * 60 * 60 * 12;
        getServer().getScheduler().runTaskTimerAsynchronously(this, () -> {
            if (stateManager.isWiping() || !stateManager.setPurging(false, true)) {
                return;
            }
            try {
                long cutoff = System.currentTimeMillis() - (days * 24L * 3600L * 1000L);
                runPurgeBatch(new Timestamp(cutoff), 0);
            } catch (Exception ex) {
                getLogger().warning(messages.get("console.purge-start-failed", "error", ex.getMessage()));
                stateManager.setPurging(false);
            }
        }, 1200L, periodTicks);
    }

    private void runPurgeBatch(Timestamp cutoff, int totalDeleted) {
        if (stateManager.isWiping()) {
            stateManager.setPurging(false);
            return;
        }

        database.queryAsync("purge", 0, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(Schema.purgeBatch())) {
                statement.setTimestamp(1, cutoff);
                statement.setInt(2, BATCH_LIMIT);
                return statement.executeUpdate();
            }
        }).thenAccept(deleted -> {
            int total = totalDeleted + deleted;
            if (deleted >= BATCH_LIMIT) {
                getServer().getScheduler().runTaskLaterAsynchronously(this, () -> runPurgeBatch(cutoff, total), 40L);
            } else {
                stateManager.setPurging(false);
                if (total > 0) {
                    getLogger().info(messages.get("console.purge-done", "count", total));
                }
            }
        });
    }

    private void flushOnShutdown() {
        if (stateManager.isWiping() || logQueue.isEmpty() || database == null) {
            return;
        }

        List<LogEntry> batch = drainQueue();
        if (batch.isEmpty()) {
            return;
        }

        try (Connection connection = database.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(Schema.insert())) {
                for (LogEntry entry : batch) {
                    bind(statement, entry);
                    statement.addBatch();
                }
                statement.executeBatch();
            }
            connection.commit();
            getLogger().info(messages.get("console.shutdown-flush", "count", batch.size()));
        } catch (Exception ex) {
            getLogger().severe(messages.get("console.shutdown-failed", "error", ex.getMessage()));
            for (LogEntry entry : batch) {
                saveFailedLog(entry);
            }
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equalsIgnoreCase("invlog")) {
            return false;
        }

        if (args.length == 0) {
            sendHelp(sender);
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "reload":
                if (!sender.hasPermission("invlog.reload")) {
                    sender.sendMessage(messages.get("command.no-permission"));
                    return true;
                }
                reloadConfig();
                reloadConfigValues();
                sender.sendMessage(messages.get("command.reloaded", "server", serverName));
                return true;

            case "status":
                if (!sender.hasPermission("invlog.reload")) {
                    sender.sendMessage(messages.get("command.no-permission"));
                    return true;
                }
                sender.sendMessage(messages.get("command.status-header"));
                sender.sendMessage(messages.get("command.status-server", "server", serverName));
                sender.sendMessage(messages.get("command.status-storage", "dialect", database.getDialect()));
                sender.sendMessage(messages.get("command.status-queue", "count", logQueue.size()));
                sender.sendMessage(messages.get("command.status-tasks", "count", pendingJoinTasks.size()));
                return true;

            case "wipe":
                if (!sender.hasPermission("invlog.wipe")) {
                    sender.sendMessage(messages.get("command.no-permission"));
                    return true;
                }
                if (stateManager.isWiping()) {
                    sender.sendMessage(messages.get("command.wipe-running"));
                    return true;
                }

                if (args.length >= 2 && args[1].equalsIgnoreCase("confirm")) {
                    Long requestedAt = wipeConfirmations.remove(sender.getName());
                    if (requestedAt == null || (System.currentTimeMillis() - requestedAt) > 15000L) {
                        sender.sendMessage(messages.get("command.wipe-expired"));
                        return true;
                    }
                    runWipeTask(sender);
                } else {
                    wipeConfirmations.put(sender.getName(), System.currentTimeMillis());
                    sender.sendMessage(messages.get("command.wipe-warning"));
                    sender.sendMessage(messages.get("command.wipe-confirm"));
                }
                return true;

            default:
                if (!sender.hasPermission("invlog.use")) {
                    sender.sendMessage(messages.get("command.no-permission"));
                    return true;
                }
                if (!(sender instanceof Player)) {
                    sender.sendMessage(messages.get("command.player-only"));
                    return true;
                }
                historyGUI.open((Player) sender, args[0]);
                return true;
        }
    }

    private void sendHelp(CommandSender sender) {
        sender.sendMessage(messages.get("command.help-line"));
        sender.sendMessage(messages.get("command.help-header"));
        sender.sendMessage("");

        if (sender.hasPermission("invlog.use")) {
            sender.sendMessage(messages.get("command.help-history"));
            sender.sendMessage(messages.get("command.help-history-desc"));
        }
        if (sender.hasPermission("invlog.reload")) {
            sender.sendMessage(messages.get("command.help-status"));
            sender.sendMessage(messages.get("command.help-status-desc"));
            sender.sendMessage(messages.get("command.help-reload"));
            sender.sendMessage(messages.get("command.help-reload-desc"));
        }
        if (sender.hasPermission("invlog.wipe")) {
            sender.sendMessage(messages.get("command.help-wipe"));
            sender.sendMessage(messages.get("command.help-wipe-desc"));
        }

        sender.sendMessage("");
        sender.sendMessage(messages.get("command.help-hint-1"));
        sender.sendMessage(messages.get("command.help-hint-2"));
        sender.sendMessage(messages.get("command.help-line"));
    }

    private void runWipeTask(CommandSender sender) {
        sender.sendMessage(messages.get("command.wipe-started"));

        queueLock.lock();
        try {
            stateManager.setWiping(true);
        } finally {
            queueLock.unlock();
        }

        getServer().getScheduler().runTaskAsynchronously(this, () -> {
            try {
                int attempts = 0;
                while (stateManager.isBatchRunning() && attempts < 60) {
                    Thread.sleep(50);
                    attempts++;
                }

                if (stateManager.isBatchRunning()) {
                    getLogger().severe(messages.get("console.wipe-timeout"));
                    sender.sendMessage(messages.get("command.wipe-error"));
                    return;
                }

                queueLock.lock();
                try {
                    logQueue.clear();
                } finally {
                    queueLock.unlock();
                }

                try (Connection connection = database.getConnection()) {
                    int deleted;
                    do {
                        try (PreparedStatement statement = connection.prepareStatement(Schema.wipeBatch())) {
                            statement.setInt(1, BATCH_LIMIT);
                            deleted = statement.executeUpdate();
                        }
                        if (deleted > 0) {
                            Thread.sleep(50);
                        }
                    } while (deleted > 0);

                    sender.sendMessage(messages.get("command.wipe-done"));
                } catch (Exception ex) {
                    getLogger().severe(messages.get("console.wipe-failed", "error", ex.getMessage()));
                    sender.sendMessage(messages.get("command.wipe-error"));
                }
            } catch (InterruptedException ex) {
                sender.sendMessage(messages.get("command.wipe-interrupted"));
                Thread.currentThread().interrupt();
            } finally {
                queueLock.lock();
                try {
                    logQueue.addAll(postWipeQueue);
                    postWipeQueue.clear();
                    stateManager.setWiping(false);
                } finally {
                    queueLock.unlock();
                }
            }
        });
    }
}
