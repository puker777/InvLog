package hp.invlog.puker777;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.sql.Timestamp;
import java.util.UUID;

/**
 * Captures snapshots on join, quit, death and kill.
 *
 * <p>All handlers run at {@link org.bukkit.event.EventPriority#MONITOR} so the inventory seen here
 * is the final one, after keep-inventory and drop handling from other plugins.
 */
public final class EventListener implements Listener {

    private final Main plugin;

    private final InventorySerializer serializerWithEnder;
    private final InventorySerializer serializerWithoutEnder;

    public EventListener(Main plugin) {
        this.plugin = plugin;
        this.serializerWithEnder    = new InventorySerializer(plugin.getLogger(), true);
        this.serializerWithoutEnder = new InventorySerializer(plugin.getLogger(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        final Player player = event.getPlayer();
        final UUID   uuid   = player.getUniqueId();
        final long   delay  = plugin.getConfig().getLong("join-log-delay-ticks", 20L);

        BukkitTask[] taskRef = {null};
        BukkitRunnable runnable = new BukkitRunnable() {
            @Override
            public void run() {
                plugin.untrackJoinTask(taskRef[0]);
                Player p = plugin.getServer().getPlayer(uuid);
                if (p == null || !p.isOnline()) return;
                captureAndQueue(p, "JOIN", "on-join");
            }
        };
        taskRef[0] = runnable.runTaskLater(plugin, delay);
        plugin.trackJoinTask(taskRef[0]);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onQuit(PlayerQuitEvent event) {

        captureAndQueue(event.getPlayer(), "QUIT", "on-quit");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player victim = event.getEntity();
        captureAndQueue(victim, "DEATH", "on-death");

        Player killer = victim.getKiller();
        if (killer != null && !killer.getUniqueId().equals(victim.getUniqueId())) {
            captureAndQueue(killer, "KILL", "on-kill");
        }
    }

    private void captureAndQueue(Player player, String eventType, String enderConfigKey) {
        boolean includeEnder = plugin.getConfig().getBoolean(
                "log-ender-chest." + enderConfigKey, false);

        InventorySerializer serializer = includeEnder
                ? serializerWithEnder
                : serializerWithoutEnder;

        String json;
        try {
            json = serializer.serialize(player);
        } catch (Throwable t) {
            plugin.getLogger().warning(plugin.getMessages().get("console.serialize-failed",
                    "player", player.getName(), "error", t.getMessage()));
            return;
        }

        Location loc = player.getLocation();
        LogEntry entry = new LogEntry(
                player.getUniqueId().toString(),
                player.getName(),
                eventType,
                new Timestamp(System.currentTimeMillis()),
                json,
                plugin.getServerName(),
                loc.getWorld() != null ? loc.getWorld().getName() : null,
                loc.getX(), loc.getY(), loc.getZ(),

                player.getLevel(),
                player.getExp()
        );

        plugin.queueLogEntry(entry);
    }
}
