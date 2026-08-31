package hp.invlog.puker777;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import hp.invlog.puker777.api.InventoryRestoreEvent;
import hp.invlog.puker777.storage.Database;
import hp.invlog.puker777.storage.Schema;

import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The chest based interface for browsing, comparing and restoring snapshots.
 *
 * <p>Restores always fire {@link hp.invlog.puker777.api.InventoryRestoreEvent} before touching the player.
 */
public final class InventoryHistoryGUI implements Listener {

    private static final int GUI_SIZE = 54;
    private static final ItemStack[] NO_ITEMS = new ItemStack[0];
    private static final int ITEMS_PER_PAGE = 45;

    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.legacySection();

    private final Main plugin;
    private final Database database;
    private final Messages msg;

    private final Map<UUID, Integer>             viewerPage         = new ConcurrentHashMap<>();
    private final Map<UUID, Integer>             viewerContentsPage = new ConcurrentHashMap<>();
    private final Map<UUID, List<SnapshotEntry>> cachedSnapshots    = new ConcurrentHashMap<>();
    private final Map<UUID, InventoryHolder>     activeGUIs         = new ConcurrentHashMap<>();
    private final Set<UUID>                      loadingViewers     = ConcurrentHashMap.newKeySet();
    private final Map<UUID, String>              viewerTargetPlayer = new ConcurrentHashMap<>();

    public static final class HistoryHolder implements InventoryHolder {
        private final UUID viewerUuid;
        private final Inventory inventory;
        private boolean loadError = false;

        public HistoryHolder(UUID viewerUuid, int size, Component title) {
            this.viewerUuid = viewerUuid;
            int validatedSize = Math.max(9, Math.min(54, ((size + 8) / 9) * 9));
            this.inventory = Bukkit.createInventory(this, validatedSize, title);
        }

        public UUID getViewerUuid() { return viewerUuid; }
        public void setLoadError(boolean loadError) { this.loadError = loadError; }
        public boolean hasLoadError() { return loadError; }

        @Override
        public Inventory getInventory() { return inventory; }
    }

    public static final class ContentsHolder implements InventoryHolder {
        private final UUID viewerUuid;
        private final Inventory inventory;
        private final SnapshotEntry snapshot;
        private final boolean isEnder;

        public ContentsHolder(UUID viewerUuid, int size, Component title, SnapshotEntry snapshot, boolean isEnder) {
            this.viewerUuid = viewerUuid;
            this.snapshot = snapshot;
            this.isEnder = isEnder;
            int validatedSize = Math.max(9, Math.min(54, ((size + 8) / 9) * 9));
            this.inventory = Bukkit.createInventory(this, validatedSize, title);
        }

        public UUID getViewerUuid() { return viewerUuid; }
        public SnapshotEntry getSnapshot() { return snapshot; }
        public boolean isEnder() { return isEnder; }

        @Override
        public Inventory getInventory() { return inventory; }
    }

    public enum RestoreKind {
        INVENTORY,
        ENDER,
        EXPERIENCE
    }

    public static final class ConfirmRestoreHolder implements InventoryHolder {
        private final UUID viewerUuid;
        private final Inventory inventory;
        private final SnapshotEntry snapshot;
        private final RestoreKind kind;
        private final boolean fromEnderView;

        public ConfirmRestoreHolder(UUID viewerUuid, Component title, SnapshotEntry snapshot,
                                    RestoreKind kind, boolean fromEnderView) {
            this.viewerUuid = viewerUuid;
            this.snapshot = snapshot;
            this.kind = kind;
            this.fromEnderView = fromEnderView;
            this.inventory = Bukkit.createInventory(this, 27, title);
        }

        public UUID getViewerUuid() { return viewerUuid; }
        public SnapshotEntry getSnapshot() { return snapshot; }
        public RestoreKind getKind() { return kind; }
        public boolean isFromEnderView() { return fromEnderView; }

        @Override
        public Inventory getInventory() { return inventory; }
    }

    public static final class CompareHolder implements InventoryHolder {
        private final UUID viewerUuid;
        private final Inventory inventory;
        private final SnapshotEntry snapshot;
        private final boolean isEnder;

        public CompareHolder(UUID viewerUuid, Component title, SnapshotEntry snapshot, boolean isEnder) {
            this.viewerUuid = viewerUuid;
            this.snapshot = snapshot;
            this.isEnder = isEnder;
            int size = isEnder ? 36 : 54;
            this.inventory = Bukkit.createInventory(this, size, title);
        }

        public UUID getViewerUuid() { return viewerUuid; }
        public SnapshotEntry getSnapshot() { return snapshot; }
        public boolean isEnder() { return isEnder; }

        @Override
        public Inventory getInventory() { return inventory; }
    }

    public InventoryHistoryGUI(Main plugin, Database database) {
        this.plugin = plugin;
        this.database = database;
        this.msg = plugin.getMessages();
    }

    public void open(Player viewer, String targetName) {
        if (loadingViewers.contains(viewer.getUniqueId())) {
            viewer.sendMessage(msg.get("history.already-loading"));
            return;
        }

        loadingViewers.add(viewer.getUniqueId());
        viewer.sendMessage(msg.get("history.loading", "player", targetName));
        viewerTargetPlayer.put(viewer.getUniqueId(), targetName);

        cachedSnapshots.remove(viewer.getUniqueId());
        viewerPage.remove(viewer.getUniqueId());
        viewerContentsPage.remove(viewer.getUniqueId());

        List<SnapshotEntry> fallback = new ArrayList<>();
        database.queryAsync("history", fallback, conn -> {
            List<SnapshotEntry> list = new ArrayList<>();
            try (var ps = conn.prepareStatement(Schema.selectHistory())) {
                ps.setString(1, targetName);
                ps.setInt(2, plugin.getHistoryLimit());
                try (ResultSet rs = ps.executeQuery()) {
                    java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
                    sdf.setTimeZone(java.util.TimeZone.getTimeZone("Europe/Moscow"));
                    while (rs.next()) {
                        java.sql.Timestamp ts = rs.getTimestamp("timestamp");
                        String timeStr = ts != null ? sdf.format(ts) : rs.getString("timestamp");
                        list.add(new SnapshotEntry(
                                rs.getString("event_type"),
                                timeStr,
                                rs.getString("server_name"),
                                rs.getString("inventory_json"),
                                rs.getString("world"),
                                rs.getDouble("x"),
                                rs.getDouble("y"),
                                rs.getDouble("z"),
                                (Integer) rs.getObject("exp_level"),
                                rs.getObject("exp_progress") == null ? null : rs.getFloat("exp_progress")
                        ));
                    }
                }
            }
            return list;
        }).exceptionally(ex -> {
            Bukkit.getScheduler().runTask(plugin, () -> {
                loadingViewers.remove(viewer.getUniqueId());
                viewer.sendMessage(msg.get("history.load-error"));
            });
            return new ArrayList<>();
        }).thenAccept(snapshots -> {
            Bukkit.getScheduler().runTask(plugin, () -> {
                try {
                    if (!viewer.isOnline()) return;

                    if (snapshots.isEmpty()) {
                        viewer.sendMessage(msg.get("history.empty", "player", targetName));
                        return;
                    }
                    cachedSnapshots.put(viewer.getUniqueId(), snapshots);
                    viewerPage.put(viewer.getUniqueId(), 0);
                    openHistoryGUI(viewer);
                } finally {
                    loadingViewers.remove(viewer.getUniqueId());
                }
            });
        });
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();


        event.getPlayer().closeInventory();

        cachedSnapshots.remove(uuid);
        viewerPage.remove(uuid);
        viewerContentsPage.remove(uuid);
        activeGUIs.remove(uuid);
        loadingViewers.remove(uuid);
        viewerTargetPlayer.remove(uuid);
    }

    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player)) return;
        Player player = (Player) event.getPlayer();
        UUID uuid = player.getUniqueId();

        InventoryHolder activeHolder = activeGUIs.get(uuid);
        if (activeHolder == null) return;

        InventoryHolder closedHolder = event.getInventory().getHolder();


        if (closedHolder == activeHolder) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                boolean stillInOurGUI = false;
                if (player.isOnline()) {
                    InventoryHolder currentHolder = player.getOpenInventory().getTopInventory().getHolder();
                    if (currentHolder instanceof HistoryHolder || currentHolder instanceof ContentsHolder) {
                        stillInOurGUI = true;
                    }
                }
                if (!stillInOurGUI) {
                    cachedSnapshots.remove(uuid);
                    viewerPage.remove(uuid);
                    viewerContentsPage.remove(uuid);
                    loadingViewers.remove(uuid);
                    viewerTargetPlayer.remove(uuid);
                    activeGUIs.remove(uuid, activeHolder);
                }
            }, 1L);
        }
    }

    private void openHistoryGUI(Player viewer) {
        List<SnapshotEntry> snapshots = cachedSnapshots.getOrDefault(viewer.getUniqueId(), Collections.emptyList());
        int page = viewerPage.getOrDefault(viewer.getUniqueId(), 0);
        int totalPages = Math.max(1, (int) Math.ceil(snapshots.size() / (double) ITEMS_PER_PAGE));
        page = Math.min(page, totalPages - 1);
        viewerPage.put(viewer.getUniqueId(), page);

        int start = page * ITEMS_PER_PAGE;
        int end   = Math.min(start + ITEMS_PER_PAGE, snapshots.size());

        HistoryHolder holder = new HistoryHolder(viewer.getUniqueId(), GUI_SIZE, deserialize(msg.get("history.title")));
        Inventory inv = holder.getInventory();

        for (int i = start; i < end; i++) {
            inv.setItem(i - start, makeSnapshotItem(snapshots.get(i)));
        }
        inv.setItem(45, createArrow(msg.get("navigation.previous"), page > 0));
        inv.setItem(53, createArrow(msg.get("navigation.next"), (page + 1) < totalPages));

        activeGUIs.put(viewer.getUniqueId(), holder);
        viewer.openInventory(inv);
    }

    private ItemStack makeSnapshotItem(SnapshotEntry snap) {
        Material material;
        String   name;
        switch (snap.eventType) {
            case "JOIN":  material = Material.WARPED_DOOR;     name = msg.get("history.event-join");      break;
            case "QUIT":  material = Material.CRIMSON_DOOR;    name = msg.get("history.event-quit");     break;
            case "DEATH": material = Material.SKELETON_SKULL;  name = msg.get("history.event-death");    break;
            case "KILL":  material = Material.NETHERITE_SWORD; name = msg.get("history.event-kill");  break;
            default:      material = Material.BOOK;            name = "§7§l" + snap.eventType;
        }

        ItemStack item = new ItemStack(material);
        ItemMeta  meta = item.getItemMeta();
        meta.displayName(deserialize(name + " §8| §f" + snap.timestamp));

        List<Component> lore = new ArrayList<>();
        lore.add(deserialize(msg.get("history.entry-server", "server", snap.server)));
        if (snap.world != null) {
            String coordsFormatted = String.format(java.util.Locale.US, "%.0f, %.0f, %.0f", snap.x, snap.y, snap.z);
            lore.add(deserialize(msg.get("history.entry-location", "location", snap.world + " (" + coordsFormatted + ")")));
        }
        lore.add(deserialize(""));
        lore.add(deserialize(msg.get("history.entry-click")));

        meta.lore(lore);
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player)) return;
        Player viewer = (Player) event.getWhoClicked();

        InventoryHolder holder = event.getInventory().getHolder();
        if (holder instanceof HistoryHolder) {
            HistoryHolder historyHolder = (HistoryHolder) holder;
            if (!historyHolder.getViewerUuid().equals(viewer.getUniqueId())) {
                event.setCancelled(true);
                return;
            }
            event.setCancelled(true);

            if (historyHolder.hasLoadError()) {
                return;
            }

            ItemStack clicked = event.getCurrentItem();
            if (clicked == null || clicked.getType().isAir()) return;
            int slot = event.getSlot();

            if (slot == 45 && clicked.getType() == Material.ARROW) {
                int page = viewerPage.getOrDefault(viewer.getUniqueId(), 0);
                if (page > 0) {
                    viewerPage.put(viewer.getUniqueId(), page - 1);
                    openHistoryGUI(viewer);
                }
                return;
            }
            if (slot == 53 && clicked.getType() == Material.ARROW) {
                int page = viewerPage.getOrDefault(viewer.getUniqueId(), 0);
                List<SnapshotEntry> all = cachedSnapshots.getOrDefault(viewer.getUniqueId(), Collections.emptyList());
                int totalPages = (int) Math.ceil(all.size() / (double) ITEMS_PER_PAGE);
                if ((page + 1) < totalPages) {
                    viewerPage.put(viewer.getUniqueId(), page + 1);
                    openHistoryGUI(viewer);
                }
                return;
            }
            if (slot < ITEMS_PER_PAGE) {
                List<SnapshotEntry> snapshots = cachedSnapshots.getOrDefault(viewer.getUniqueId(), Collections.emptyList());
                int page  = viewerPage.getOrDefault(viewer.getUniqueId(), 0);
                int index = page * ITEMS_PER_PAGE + slot;
                if (index >= snapshots.size()) return;

                viewerContentsPage.put(viewer.getUniqueId(), page);
                showContentsGUI(viewer, snapshots.get(index), false);
            }

        } else if (holder instanceof ContentsHolder) {
            ContentsHolder contentsHolder = (ContentsHolder) holder;
            if (!contentsHolder.getViewerUuid().equals(viewer.getUniqueId())) {
                event.setCancelled(true);
                return;
            }
            event.setCancelled(true);
            ItemStack clicked = event.getCurrentItem();
            if (clicked == null) return;

            int slot = event.getSlot();
            SnapshotEntry snap = contentsHolder.getSnapshot();

            if (contentsHolder.isEnder()) {
                if (slot == 27 && clicked.getType() == Material.ARROW) {
                    showContentsGUI(viewer, snap, false);
                } else if (slot == 31 && clicked.getType() == Material.TOTEM_OF_UNDYING) {
                    showConfirmRestoreGUI(viewer, snap, RestoreKind.ENDER, true);
                } else if (slot == 33 && clicked.getType() == Material.COMPASS) {
                    showCompareGUI(viewer, snap, true);
                }
            } else {
                if (slot == 45 && clicked.getType() == Material.ARROW) {
                    int savedPage = viewerContentsPage.getOrDefault(viewer.getUniqueId(), 0);
                    viewerPage.put(viewer.getUniqueId(), savedPage);
                    openHistoryGUI(viewer);
                } else if (slot == 49 && clicked.getType() == Material.TOTEM_OF_UNDYING) {
                    if (isExperienceClick(event)) {
                        requestExperienceRestore(viewer, snap, false);
                    } else {
                        showConfirmRestoreGUI(viewer, snap, RestoreKind.INVENTORY, false);
                    }
                } else if (slot == 51 && clicked.getType() == Material.COMPASS) {
                    showCompareGUI(viewer, snap, false);
                } else if (slot == 53 && clicked.getType() == Material.ENDER_CHEST) {
                    showContentsGUI(viewer, snap, true);
                }
            }
        } else if (holder instanceof ConfirmRestoreHolder) {
            ConfirmRestoreHolder confirmHolder = (ConfirmRestoreHolder) holder;
            if (!confirmHolder.getViewerUuid().equals(viewer.getUniqueId())) {
                event.setCancelled(true);
                return;
            }
            event.setCancelled(true);
            ItemStack clicked = event.getCurrentItem();
            if (clicked == null) return;

            int slot = event.getSlot();
            SnapshotEntry snap = confirmHolder.getSnapshot();
            RestoreKind kind = confirmHolder.getKind();
            boolean backToEnder = confirmHolder.isFromEnderView();

            if (slot == 11 && clicked.getType() == Material.RED_WOOL) {

                showContentsGUI(viewer, snap, backToEnder);
            } else if (slot == 15 && clicked.getType() == Material.GREEN_WOOL) {

                String targetName = viewerTargetPlayer.get(viewer.getUniqueId());
                if (targetName == null) {
                    viewer.sendMessage(msg.get("restore.no-target"));
                    showContentsGUI(viewer, snap, backToEnder);
                    return;
                }
                Player target = Bukkit.getPlayerExact(targetName);
                if (target == null || !target.isOnline()) {
                    viewer.sendMessage(msg.get("restore.offline", "player", targetName));
                    showContentsGUI(viewer, snap, backToEnder);
                    return;
                }

                if (kind == RestoreKind.EXPERIENCE) {
                    if (!snap.hasExperience()) {
                        viewer.sendMessage(msg.get("restore.no-experience-short"));
                        showContentsGUI(viewer, snap, backToEnder);
                        return;
                    }
                    if (!fireRestoreEvent(target, viewer, InventoryRestoreEvent.Type.EXPERIENCE,
                            NO_ITEMS, snap.expLevel, snap.expProgress)) {
                        showContentsGUI(viewer, snap, backToEnder);
                        return;
                    }

                    int beforeLevel = target.getLevel();
                    applyExperience(target, snap);
                    viewer.sendMessage(msg.get("restore.done-experience",
                            "player", targetName,
                            "before", beforeLevel,
                            "after", snap.expLevel,
                            "points", snap.totalExp()));
                    target.sendMessage(msg.get("restore.notify-experience", "level", snap.expLevel));
                } else if (kind == RestoreKind.ENDER) {
                    ItemStack[] items = InventorySerializer.deserializeEnderChest(snap.inventoryJson, plugin.getLogger(), null);
                    if (!fireRestoreEvent(target, viewer, InventoryRestoreEvent.Type.ENDER_CHEST, items, 0, 0.0f)) {
                        showContentsGUI(viewer, snap, backToEnder);
                        return;
                    }

                    target.getEnderChest().setContents(items);
                    viewer.sendMessage(msg.get("restore.done-ender", "player", targetName));
                    target.sendMessage(msg.get("restore.notify-ender"));
                } else {
                    ItemStack[] items = InventorySerializer.deserialize(snap.inventoryJson, plugin.getLogger(), null);
                    if (!fireRestoreEvent(target, viewer, InventoryRestoreEvent.Type.INVENTORY, items, 0, 0.0f)) {
                        showContentsGUI(viewer, snap, backToEnder);
                        return;
                    }

                    target.getInventory().setContents(Arrays.copyOfRange(items, 0, 36));
                    target.getInventory().setArmorContents(Arrays.copyOfRange(items, 36, 40));
                    target.getInventory().setItemInOffHand(items[40]);
                    viewer.sendMessage(msg.get("restore.done-inventory", "player", targetName));
                    target.sendMessage(msg.get("restore.notify-inventory"));
                }
                logRestore(viewer, targetName, snap, kind);
                showContentsGUI(viewer, snap, backToEnder);
            }
        } else if (holder instanceof CompareHolder) {
            CompareHolder compareHolder = (CompareHolder) holder;
            if (!compareHolder.getViewerUuid().equals(viewer.getUniqueId())) {
                event.setCancelled(true);
                return;
            }
            event.setCancelled(true);
            ItemStack clicked = event.getCurrentItem();
            if (clicked == null) return;

            int slot = event.getSlot();
            SnapshotEntry snap = compareHolder.getSnapshot();

            int backSlot = compareHolder.isEnder() ? 27 : 45;
            if (slot == backSlot && clicked.getType() == Material.ARROW) {
                showContentsGUI(viewer, snap, compareHolder.isEnder());
            }
        }
    }

    private void showContentsGUI(Player viewer, SnapshotEntry snap, boolean isEnder) {
        String titleStr = msg.get(isEnder ? "contents.title-ender" : "contents.title");
        int size = isEnder ? 36 : 54;
        ContentsHolder holder = new ContentsHolder(viewer.getUniqueId(), size, deserialize(titleStr), snap, isEnder);
        Inventory inv = holder.getInventory();

        List<SnapshotEntry> snapshots = cachedSnapshots.getOrDefault(viewer.getUniqueId(), Collections.emptyList());
        int index = snapshots.indexOf(snap);
        boolean hasPrev = (index != -1 && index + 1 < snapshots.size());

        if (isEnder) {
            ItemStack[] items = InventorySerializer.deserializeEnderChest(
                    snap.inventoryJson,
                    plugin.getLogger(),
                    null
            );
            for (int i = 0; i < items.length && i < 27; i++) {
                if (items[i] != null && !items[i].getType().isAir()) {
                    inv.setItem(i, items[i]);
                }
            }
            inv.setItem(27, createBackToInventoryArrow());
            inv.setItem(31, createRestoreButton(true));
            if (hasPrev) {
                inv.setItem(33, createCompareButton());
            } else {
                inv.setItem(33, createDisabledCompareButton());
            }
        } else {
            ItemStack[] items = InventorySerializer.deserialize(
                    snap.inventoryJson,
                    plugin.getLogger(),
                    null
            );
            for (int i = 0; i < items.length && i < 41; i++) {
                if (items[i] != null && !items[i].getType().isAir()) {
                    inv.setItem(i, items[i]);
                }
            }
            inv.setItem(45, createBackArrow());
            inv.setItem(49, createRestoreButton(false));
            if (hasPrev) {
                inv.setItem(51, createCompareButton());
            } else {
                inv.setItem(51, createDisabledCompareButton());
            }
            inv.setItem(53, createEnderChestButton());
        }

        activeGUIs.put(viewer.getUniqueId(), holder);
        viewer.openInventory(inv);
    }

    private void showConfirmRestoreGUI(Player viewer, SnapshotEntry snap, RestoreKind kind, boolean fromEnderView) {
        String titleStr;
        switch (kind) {
            case ENDER:      titleStr = msg.get("restore.confirm-title-ender");      break;
            case EXPERIENCE: titleStr = msg.get("restore.confirm-title-experience"); break;
            default:         titleStr = msg.get("restore.confirm-title-inventory");  break;
        }
        ConfirmRestoreHolder holder = new ConfirmRestoreHolder(
                viewer.getUniqueId(), deserialize(titleStr), snap, kind, fromEnderView);
        Inventory inv = holder.getInventory();

        ItemStack grayPanel = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta panelMeta = grayPanel.getItemMeta();
        panelMeta.displayName(deserialize(" "));
        grayPanel.setItemMeta(panelMeta);
        for (int i = 0; i < 27; i++) {
            inv.setItem(i, grayPanel);
        }

        ItemStack cancelBtn = new ItemStack(Material.RED_WOOL);
        ItemMeta cancelMeta = cancelBtn.getItemMeta();
        cancelMeta.displayName(deserialize(msg.get("restore.confirm-cancel")));
        cancelMeta.lore(Collections.singletonList(deserialize(msg.get("restore.confirm-cancel-lore"))));
        cancelBtn.setItemMeta(cancelMeta);
        inv.setItem(11, cancelBtn);

        ItemStack confirmBtn = new ItemStack(Material.GREEN_WOOL);
        ItemMeta confirmMeta = confirmBtn.getItemMeta();
        confirmMeta.displayName(deserialize(msg.get("restore.confirm-accept")));
        confirmMeta.lore(Collections.singletonList(deserialize(msg.get(kind == RestoreKind.EXPERIENCE
                ? "restore.confirm-accept-experience"
                : "restore.confirm-accept-items"))));
        confirmBtn.setItemMeta(confirmMeta);
        inv.setItem(15, confirmBtn);

        String targetName = viewerTargetPlayer.get(viewer.getUniqueId());
        Material infoIcon;
        switch (kind) {
            case ENDER:      infoIcon = Material.ENDER_CHEST;       break;
            case EXPERIENCE: infoIcon = Material.EXPERIENCE_BOTTLE; break;
            default:         infoIcon = Material.CHEST;             break;
        }
        ItemStack info = new ItemStack(infoIcon);
        ItemMeta infoMeta = info.getItemMeta();
        infoMeta.displayName(deserialize(msg.get("restore.confirm-details")));
        List<Component> infoLore = new ArrayList<>(Arrays.asList(
                deserialize(msg.get("restore.confirm-target",
                        "player", targetName != null ? targetName : msg.get("restore.unknown-target"))),
                deserialize(msg.get("restore.confirm-time", "time", snap.timestamp)),
                deserialize(msg.get("restore.confirm-type", "type", title(kind)))
        ));
        if (kind == RestoreKind.EXPERIENCE && snap.hasExperience()) {
            Player preview = targetName != null ? Bukkit.getPlayerExact(targetName) : null;
            if (preview != null) {
                infoLore.add(deserialize(msg.get("restore.confirm-exp-current", "level", preview.getLevel())));
            }
            infoLore.add(deserialize(msg.get("restore.confirm-exp-new",
                    "level", snap.expLevel, "points", snap.totalExp())));
        }
        infoMeta.lore(infoLore);
        info.setItemMeta(infoMeta);
        inv.setItem(13, info);

        activeGUIs.put(viewer.getUniqueId(), holder);
        viewer.openInventory(inv);
    }

    private void showCompareGUI(Player viewer, SnapshotEntry currentSnap, boolean isEnder) {
        List<SnapshotEntry> snapshots = cachedSnapshots.getOrDefault(viewer.getUniqueId(), Collections.emptyList());
        int index = snapshots.indexOf(currentSnap);
        if (index == -1 || index + 1 >= snapshots.size()) {
            viewer.sendMessage(msg.get("compare.not-found"));
            return;
        }
        SnapshotEntry prevSnap = snapshots.get(index + 1);

        CompareHolder holder = new CompareHolder(viewer.getUniqueId(), deserialize(msg.get("compare.title")), currentSnap, isEnder);
        Inventory inv = holder.getInventory();

        ItemStack[] currentItems = isEnder
            ? InventorySerializer.deserializeEnderChest(currentSnap.inventoryJson, plugin.getLogger(), null)
            : InventorySerializer.deserialize(currentSnap.inventoryJson, plugin.getLogger(), null);

        ItemStack[] prevItems = isEnder
            ? InventorySerializer.deserializeEnderChest(prevSnap.inventoryJson, plugin.getLogger(), null)
            : InventorySerializer.deserialize(prevSnap.inventoryJson, plugin.getLogger(), null);

        List<String> ignoredPdcKeys = plugin.getConfig().getStringList("ignored-pdc-keys");
        if (ignoredPdcKeys == null || ignoredPdcKeys.isEmpty()) {
            ignoredPdcKeys = Arrays.asList("timestamp", "uuid", "session", "sync", "husksync");
        }

        int maxSlots = isEnder ? 27 : 41;

        for (int i = 0; i < maxSlots; i++) {
            ItemStack cur = i < currentItems.length ? currentItems[i] : null;
            ItemStack prev = i < prevItems.length ? prevItems[i] : null;

            if ((cur == null || cur.getType().isAir()) && (prev == null || prev.getType().isAir())) {
                continue;
            }

            if (cur != null && !cur.getType().isAir() && (prev == null || prev.getType().isAir())) {
                ItemStack cloned = cur.clone();
                appendLore(cloned, Arrays.asList(
                        deserialize(""),
                        deserialize(msg.get("compare.added")),
                        deserialize(msg.get("compare.slot-empty-before"))
                ));
                inv.setItem(i, cloned);
            } else if ((cur == null || cur.getType().isAir()) && prev != null && !prev.getType().isAir()) {
                ItemStack cloned = prev.clone();
                appendLore(cloned, Arrays.asList(
                        deserialize(""),
                        deserialize(msg.get("compare.removed")),
                        deserialize(msg.get("compare.slot-empty-now"))
                ));
                inv.setItem(i, cloned);
            } else {
                if (isSimilarRobust(cur, prev, ignoredPdcKeys)) {
                    inv.setItem(i, cur);
                } else {
                    ItemStack cloned = cur.clone();
                    appendDetailedDiff(cloned, prev, ignoredPdcKeys);
                    inv.setItem(i, cloned);
                }
            }
        }

        int backArrowSlot = isEnder ? 27 : 45;
        inv.setItem(backArrowSlot, createBackToSnapshotArrow());

        activeGUIs.put(viewer.getUniqueId(), holder);
        viewer.openInventory(inv);
    }

    private static boolean isSimilarRobust(ItemStack cur, ItemStack prev, List<String> ignoredPdcKeys) {
        if (cur == prev) return true;
        if (cur == null || prev == null) return false;
        if (cur.getType() != prev.getType()) return false;
        if (cur.getAmount() != prev.getAmount()) return false;

        ItemMeta metaA = cur.getItemMeta();
        ItemMeta metaB = prev.getItemMeta();
        if (metaA == null && metaB == null) return true;
        if (metaA == null || metaB == null) return false;

        Component nameA = metaA.displayName();
        Component nameB = metaB.displayName();
        if (nameA != null && !nameA.equals(nameB)) return false;
        if (nameA == null && nameB != null) return false;

        List<Component> loreA = metaA.lore();
        List<Component> loreB = metaB.lore();
        if (!areLoreListsEqual(loreA, loreB)) return false;

        boolean hasDmgA = metaA instanceof org.bukkit.inventory.meta.Damageable;
        boolean hasDmgB = metaB instanceof org.bukkit.inventory.meta.Damageable;
        if (hasDmgA != hasDmgB) return false;
        if (hasDmgA && hasDmgB) {
            if (((org.bukkit.inventory.meta.Damageable) metaA).getDamage() != ((org.bukkit.inventory.meta.Damageable) metaB).getDamage()) {
                return false;
            }
        }

        if (!metaA.getEnchants().equals(metaB.getEnchants())) return false;

        boolean isStorageA = metaA instanceof org.bukkit.inventory.meta.EnchantmentStorageMeta;
        boolean isStorageB = metaB instanceof org.bukkit.inventory.meta.EnchantmentStorageMeta;
        if (isStorageA != isStorageB) return false;
        if (isStorageA && isStorageB) {
            org.bukkit.inventory.meta.EnchantmentStorageMeta storeA = (org.bukkit.inventory.meta.EnchantmentStorageMeta) metaA;
            org.bukkit.inventory.meta.EnchantmentStorageMeta storeB = (org.bukkit.inventory.meta.EnchantmentStorageMeta) metaB;
            if (!storeA.getStoredEnchants().equals(storeB.getStoredEnchants())) return false;
        }

        boolean isPotionA = metaA instanceof org.bukkit.inventory.meta.PotionMeta;
        boolean isPotionB = metaB instanceof org.bukkit.inventory.meta.PotionMeta;
        if (isPotionA != isPotionB) return false;
        if (isPotionA && isPotionB) {
            org.bukkit.inventory.meta.PotionMeta potA = (org.bukkit.inventory.meta.PotionMeta) metaA;
            org.bukkit.inventory.meta.PotionMeta potB = (org.bukkit.inventory.meta.PotionMeta) metaB;
            try {
                if (!potA.getBasePotionData().equals(potB.getBasePotionData())) return false;
            } catch (Throwable ignored) {}
            if (!potA.getCustomEffects().equals(potB.getCustomEffects())) return false;
        }

        Map<String, String> pdcA = getFilteredPdcMap(metaA, ignoredPdcKeys);
        Map<String, String> pdcB = getFilteredPdcMap(metaB, ignoredPdcKeys);
        if (!pdcA.equals(pdcB)) return false;

        return true;
    }

    private static boolean areLoreListsEqual(List<Component> a, List<Component> b) {
        if ((a == null || a.isEmpty()) && (b == null || b.isEmpty())) return true;
        if (a == null || b == null) return false;
        return a.equals(b);
    }

    private static Map<String, String> getFilteredPdcMap(ItemMeta meta, List<String> ignoredPdcKeys) {
        if (meta == null) return Collections.emptyMap();
        org.bukkit.persistence.PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (pdc.isEmpty()) return Collections.emptyMap();

        Map<String, String> filtered = new java.util.LinkedHashMap<>();
        for (org.bukkit.NamespacedKey key : pdc.getKeys()) {
            String keyStr = key.toString();
            boolean ignore = false;
            for (String ignored : ignoredPdcKeys) {
                if (keyStr.toLowerCase(java.util.Locale.US).contains(ignored.toLowerCase(java.util.Locale.US))) {
                    ignore = true;
                    break;
                }
            }
            if (ignore) continue;

            Object val = readPdcValue(pdc, key);
            if (val != null) {
                filtered.put(keyStr, val.toString());
            }
        }
        return filtered;
    }

    private static Object readPdcValue(org.bukkit.persistence.PersistentDataContainer pdc, org.bukkit.NamespacedKey key) {
        if (pdc.has(key, org.bukkit.persistence.PersistentDataType.STRING))
            return pdc.get(key, org.bukkit.persistence.PersistentDataType.STRING);
        if (pdc.has(key, org.bukkit.persistence.PersistentDataType.INTEGER))
            return pdc.get(key, org.bukkit.persistence.PersistentDataType.INTEGER);
        if (pdc.has(key, org.bukkit.persistence.PersistentDataType.LONG))
            return pdc.get(key, org.bukkit.persistence.PersistentDataType.LONG);
        if (pdc.has(key, org.bukkit.persistence.PersistentDataType.DOUBLE))
            return pdc.get(key, org.bukkit.persistence.PersistentDataType.DOUBLE);
        if (pdc.has(key, org.bukkit.persistence.PersistentDataType.FLOAT))
            return pdc.get(key, org.bukkit.persistence.PersistentDataType.FLOAT);
        if (pdc.has(key, org.bukkit.persistence.PersistentDataType.SHORT))
            return pdc.get(key, org.bukkit.persistence.PersistentDataType.SHORT);
        if (pdc.has(key, org.bukkit.persistence.PersistentDataType.BYTE))
            return pdc.get(key, org.bukkit.persistence.PersistentDataType.BYTE);
        if (pdc.has(key, org.bukkit.persistence.PersistentDataType.BYTE_ARRAY))
            return Arrays.toString(pdc.get(key, org.bukkit.persistence.PersistentDataType.BYTE_ARRAY));
        if (pdc.has(key, org.bukkit.persistence.PersistentDataType.INTEGER_ARRAY))
            return Arrays.toString(pdc.get(key, org.bukkit.persistence.PersistentDataType.INTEGER_ARRAY));
        if (pdc.has(key, org.bukkit.persistence.PersistentDataType.LONG_ARRAY))
            return Arrays.toString(pdc.get(key, org.bukkit.persistence.PersistentDataType.LONG_ARRAY));
        return null;
    }

    private void appendDetailedDiff(ItemStack item, ItemStack prev, List<String> ignoredPdcKeys) {
        List<Component> diff = new ArrayList<>();
        diff.add(deserialize(""));

        ItemMeta curMeta = item.getItemMeta();
        ItemMeta prevMeta = prev.getItemMeta();

        if (item.getType() != prev.getType()) {
            diff.add(deserialize(msg.get("compare.changed")));
            diff.add(deserialize("§7» ").append(getFriendlyNameComponent(prev)));
            diff.add(deserialize("§a» ").append(getFriendlyNameComponent(item)));
        } else {
            diff.add(deserialize(msg.get("compare.properties-changed")));

            if (item.getAmount() != prev.getAmount()) {
                diff.add(deserialize(msg.get("compare.amount", "before", prev.getAmount(), "after", item.getAmount())));
            }

            if (curMeta != null && prevMeta != null) {
                Component nameCur = curMeta.displayName();
                Component namePrev = prevMeta.displayName();
                if ((nameCur == null && namePrev != null) || (nameCur != null && namePrev == null) || (nameCur != null && namePrev != null && !nameCur.equals(namePrev))) {
                    Component oldC = namePrev != null ? namePrev : deserialize(msg.get("compare.empty"));
                    Component newC = nameCur != null ? nameCur : deserialize(msg.get("compare.empty"));
                    diff.add(deserialize(msg.get("compare.name", "before", "", "after", "")));
                    diff.add(deserialize("  §8» ").append(oldC));
                    diff.add(deserialize("  §a» ").append(newC));
                }

                List<Component> loreCur = curMeta.lore();
                List<Component> lorePrev = prevMeta.lore();
                if (!areLoreListsEqual(loreCur, lorePrev)) {
                    diff.add(deserialize(msg.get("compare.lore-changed")));
                }

                boolean hasDmgCur = curMeta instanceof org.bukkit.inventory.meta.Damageable;
                boolean hasDmgPrev = prevMeta instanceof org.bukkit.inventory.meta.Damageable;
                if (hasDmgCur && hasDmgPrev) {
                    int dmgCur = ((org.bukkit.inventory.meta.Damageable) curMeta).getDamage();
                    int dmgPrev = ((org.bukkit.inventory.meta.Damageable) prevMeta).getDamage();
                    if (dmgCur != dmgPrev) {
                        int maxDur = item.getType().getMaxDurability();
                        if (maxDur > 0) {
                            int durCur = maxDur - dmgCur;
                            int durPrev = maxDur - dmgPrev;
                            diff.add(deserialize(msg.get("compare.durability", "before", durPrev + "/" + maxDur, "after", durCur + "/" + maxDur)));
                        } else {
                            diff.add(deserialize(msg.get("compare.durability", "before", dmgPrev, "after", dmgCur)));
                        }
                    }
                }

                compareEnchantments(diff, prevMeta.getEnchants(), curMeta.getEnchants(), false);

                if (curMeta instanceof org.bukkit.inventory.meta.EnchantmentStorageMeta && prevMeta instanceof org.bukkit.inventory.meta.EnchantmentStorageMeta) {
                    compareEnchantments(diff,
                        ((org.bukkit.inventory.meta.EnchantmentStorageMeta) prevMeta).getStoredEnchants(),
                        ((org.bukkit.inventory.meta.EnchantmentStorageMeta) curMeta).getStoredEnchants(),
                        true
                    );
                }

                if (curMeta instanceof org.bukkit.inventory.meta.PotionMeta && prevMeta instanceof org.bukkit.inventory.meta.PotionMeta) {
                    org.bukkit.inventory.meta.PotionMeta potCur = (org.bukkit.inventory.meta.PotionMeta) curMeta;
                    org.bukkit.inventory.meta.PotionMeta potPrev = (org.bukkit.inventory.meta.PotionMeta) prevMeta;
                    try {
                        if (!potCur.getBasePotionData().equals(potPrev.getBasePotionData())) {
                            diff.add(deserialize(msg.get("compare.potion-changed", "before", potPrev.getBasePotionData().getType().name(), "after", potCur.getBasePotionData().getType().name())));
                        }
                    } catch (Throwable ignored) {}
                    if (!potCur.getCustomEffects().equals(potPrev.getCustomEffects())) {
                        diff.add(deserialize(msg.get("compare.potion-custom-changed")));
                    }
                }

                Map<String, String> pdcCur = getFilteredPdcMap(curMeta, ignoredPdcKeys);
                Map<String, String> pdcPrev = getFilteredPdcMap(prevMeta, ignoredPdcKeys);
                if (!pdcCur.equals(pdcPrev)) {
                    diff.add(deserialize(msg.get("compare.tags-changed")));
                }
            }
        }

        appendLore(item, diff);
    }

    private void compareEnchantments(List<Component> diff, Map<org.bukkit.enchantments.Enchantment, Integer> oldEnchants, Map<org.bukkit.enchantments.Enchantment, Integer> newEnchants, boolean isStored) {
        String typePrefix = isStored ? "* " : "";

        for (Map.Entry<org.bukkit.enchantments.Enchantment, Integer> entry : newEnchants.entrySet()) {
            org.bukkit.enchantments.Enchantment ench = entry.getKey();
            int newLvl = entry.getValue();
            if (!oldEnchants.containsKey(ench)) {
                diff.add(deserialize("  §a[+] " + typePrefix + getEnchantName(ench) + " " + toRoman(newLvl)));
            }
        }

        for (Map.Entry<org.bukkit.enchantments.Enchantment, Integer> entry : oldEnchants.entrySet()) {
            org.bukkit.enchantments.Enchantment ench = entry.getKey();
            int oldLvl = entry.getValue();
            if (!newEnchants.containsKey(ench)) {
                diff.add(deserialize("  §c[-] " + typePrefix + getEnchantName(ench) + " " + toRoman(oldLvl)));
            }
        }

        for (Map.Entry<org.bukkit.enchantments.Enchantment, Integer> entry : newEnchants.entrySet()) {
            org.bukkit.enchantments.Enchantment ench = entry.getKey();
            int newLvl = entry.getValue();
            if (oldEnchants.containsKey(ench)) {
                int oldLvl = oldEnchants.get(ench);
                if (oldLvl != newLvl) {
                    diff.add(deserialize("  §e[≠] " + typePrefix + getEnchantName(ench) + ": §8" + toRoman(oldLvl) + " §a-> " + toRoman(newLvl)));
                }
            }
        }
    }

    private String getEnchantName(org.bukkit.enchantments.Enchantment ench) {
        String key = ench.getKey().getKey();
        return formatName(key);
    }

    private static String formatName(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String[] parts = raw.split("_");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (sb.length() > 0) sb.append(" ");
            sb.append(Character.toUpperCase(part.charAt(0)))
              .append(part.substring(1).toLowerCase(java.util.Locale.US));
        }
        return sb.toString();
    }

    private Component getFriendlyNameComponent(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return deserialize(msg.get("compare.empty"));
        }

        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            if (meta.hasDisplayName() && meta.displayName() != null) {
                return meta.displayName();
            }

            if (meta instanceof org.bukkit.inventory.meta.BookMeta) {
                String title = ((org.bukkit.inventory.meta.BookMeta) meta).getTitle();
                if (title != null && !title.isEmpty()) {
                    return Component.text(title).decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE);
                }
            }
        }

        return Component.text(formatName(item.getType().name())).decoration(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    public static String toRoman(int level) {
        if (level <= 0) return String.valueOf(level);
        int[] values = {100, 90, 50, 40, 10, 9, 5, 4, 1};
        String[] symbols = {"C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            while (level >= values[i]) {
                level -= values[i];
                sb.append(symbols[i]);
            }
        }
        return sb.toString();
    }

    private ItemStack createDisabledCompareButton() {
        ItemStack item = new ItemStack(Material.BARRIER);
        ItemMeta  meta = item.getItemMeta();
        meta.displayName(deserialize(msg.get("compare.button-disabled")));
        meta.lore(Collections.singletonList(
                deserialize(msg.get("compare.button-disabled-lore"))
        ));
        item.setItemMeta(meta);
        return item;
    }

    private void appendLore(ItemStack item, List<Component> extraLore) {
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            List<Component> currentLore = meta.lore();
            if (currentLore == null) {
                currentLore = new ArrayList<>();
            } else {
                currentLore = new ArrayList<>(currentLore);
            }
            currentLore.addAll(extraLore);
            meta.lore(currentLore);
            item.setItemMeta(meta);
        }
    }

    private ItemStack createEnderChestButton() {
        ItemStack item = new ItemStack(Material.ENDER_CHEST);
        ItemMeta  meta = item.getItemMeta();
        meta.displayName(deserialize(msg.get("contents.ender-button")));
        meta.lore(Arrays.asList(
                deserialize(msg.get("contents.ender-button-lore")),
                deserialize(""),
                deserialize(msg.get("contents.ender-button-click"))
        ));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createBackToInventoryArrow() {
        ItemStack item = new ItemStack(Material.ARROW);
        ItemMeta  meta = item.getItemMeta();
        meta.displayName(deserialize(msg.get("contents.back-to-inventory")));
        meta.lore(Collections.singletonList(
                deserialize(msg.get("contents.ender-button-click"))
        ));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createBackToSnapshotArrow() {
        ItemStack item = new ItemStack(Material.ARROW);
        ItemMeta  meta = item.getItemMeta();
        meta.displayName(deserialize(msg.get("compare.back")));
        item.setItemMeta(meta);
        return item;
    }

    private boolean fireRestoreEvent(Player target, Player admin, InventoryRestoreEvent.Type type,
                                     ItemStack[] items, int expLevel, float expProgress) {
        InventoryRestoreEvent restoreEvent =
                new InventoryRestoreEvent(target, admin, type, items, expLevel, expProgress);
        Bukkit.getPluginManager().callEvent(restoreEvent);
        if (restoreEvent.isCancelled()) {
            admin.sendMessage(msg.get("restore.cancelled"));
            return false;
        }
        return true;
    }

    private boolean isExperienceClick(InventoryClickEvent event) {
        ClickType click = event.getClick();
        return click == ClickType.MIDDLE
                || click == ClickType.SHIFT_LEFT
                || click == ClickType.SHIFT_RIGHT;
    }

    private void requestExperienceRestore(Player viewer, SnapshotEntry snap, boolean fromEnderView) {
        if (!snap.hasExperience()) {
            viewer.sendMessage(msg.get("restore.no-experience"));
            return;
        }
        showConfirmRestoreGUI(viewer, snap, RestoreKind.EXPERIENCE, fromEnderView);
    }

    private void applyExperience(Player target, SnapshotEntry snap) {
        int level = Math.max(0, snap.expLevel);
        float progress = Math.min(1.0f, Math.max(0.0f, snap.expProgress));

        target.setLevel(level);
        target.setExp(progress);
        target.setTotalExperience(ExperienceUtil.totalExp(level, progress));
    }

    private ItemStack createRestoreButton(boolean isEnder) {
        ItemStack item = new ItemStack(Material.TOTEM_OF_UNDYING);
        ItemMeta  meta = item.getItemMeta();
        meta.displayName(deserialize(msg.get(isEnder ? "restore.button-ender" : "restore.button-inventory")));
        List<Component> lore = new ArrayList<>(Arrays.asList(
                deserialize(msg.get("restore.button-lore-1")),
                deserialize(msg.get("restore.button-lore-2")),
                deserialize(""),
                deserialize(msg.get("restore.button-click"))
        ));
        if (!isEnder) {
            lore.add(deserialize(msg.get("restore.button-experience-hint")));
        }
        meta.lore(lore);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createCompareButton() {
        ItemStack item = new ItemStack(Material.COMPASS);
        ItemMeta  meta = item.getItemMeta();
        meta.displayName(deserialize(msg.get("compare.button")));
        meta.lore(Arrays.asList(
                deserialize(msg.get("compare.button-lore-1")),
                deserialize(msg.get("compare.button-lore-2")),
                deserialize(""),
                deserialize(msg.get("compare.button-click"))
        ));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createArrow(String name, boolean enabled) {
        ItemStack item = new ItemStack(Material.ARROW);
        ItemMeta  meta = item.getItemMeta();
        meta.displayName(deserialize(enabled ? name : "§8" + name.replaceAll("§[0-9a-fA-F]", "")));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createBackArrow() {
        ItemStack item = new ItemStack(Material.ARROW);
        ItemMeta  meta = item.getItemMeta();
        meta.displayName(deserialize(msg.get("contents.back-to-history")));
        item.setItemMeta(meta);
        return item;
    }

    private String title(RestoreKind kind) {
        switch (kind) {
            case ENDER:      return msg.get("restore.type-ender");
            case EXPERIENCE: return msg.get("restore.type-experience");
            default:         return msg.get("restore.type-inventory");
        }
    }

    private void logRestore(Player admin, String targetName, SnapshotEntry snap, RestoreKind kind) {
        String timeNow = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new java.util.Date());
        String locationStr = admin.getWorld().getName() + " (" + String.format(java.util.Locale.US, "%.0f, %.0f, %.0f", admin.getLocation().getX(), admin.getLocation().getY(), admin.getLocation().getZ()) + ")";
        String typeStr = title(kind)
                + (kind == RestoreKind.EXPERIENCE && snap.hasExperience()
                        ? " (" + snap.expLevel + " / " + snap.totalExp() + ")"
                        : "");

        String logMessage = msg.get("console.restore-log",
                "time", timeNow,
                "admin", admin.getName(),
                "type", typeStr,
                "player", targetName,
                "snapshot", snap.timestamp,
                "event", snap.eventType,
                "location", locationStr);

        plugin.getLogger().info(logMessage);

        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            java.io.File logFile = new java.io.File(plugin.getDataFolder(), "restores.log");
            try {
                if (!plugin.getDataFolder().exists()) {
                    plugin.getDataFolder().mkdirs();
                }
                try (java.io.Writer w = new java.io.OutputStreamWriter(
                             new java.io.FileOutputStream(logFile, true),
                             java.nio.charset.StandardCharsets.UTF_8);
                     java.io.BufferedWriter bw = new java.io.BufferedWriter(w)) {
                    bw.write(logMessage);
                    bw.newLine();
                }
            } catch (java.io.IOException e) {
                plugin.getLogger().warning(msg.get("console.restore-log-failed", "error", e.getMessage()));
            }
        });
    }

    private static Component deserialize(String legacy) {
        return LEGACY.deserialize(legacy).decoration(TextDecoration.ITALIC, net.kyori.adventure.text.format.TextDecoration.State.FALSE);
    }

    static final class SnapshotEntry {
        final String eventType;
        final String timestamp;
        final String server;
        final String inventoryJson;
        final String world;
        final double x;
        final double y;
        final double z;
        final Integer expLevel;
        final Float expProgress;

        SnapshotEntry(String eventType, String timestamp, String server, String inventoryJson, String world,
                      double x, double y, double z, Integer expLevel, Float expProgress) {
            this.eventType     = eventType;
            this.timestamp     = timestamp;
            this.server        = server;
            this.inventoryJson = inventoryJson;
            this.world         = world;
            this.x             = x;
            this.y             = y;
            this.z             = z;
            this.expLevel      = expLevel;
            this.expProgress   = expProgress;
        }

                boolean hasExperience() {
            return expLevel != null && expProgress != null;
        }

                int totalExp() {
            return hasExperience() ? ExperienceUtil.totalExp(expLevel, expProgress) : 0;
        }
    }
}
