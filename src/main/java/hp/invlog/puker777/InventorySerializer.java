package hp.invlog.puker777;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.potion.PotionData;
import org.bukkit.potion.PotionEffect;
import org.bukkit.util.io.BukkitObjectInputStream;
import org.bukkit.util.io.BukkitObjectOutputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Converts inventories to and from the JSON stored in a snapshot.
 *
 * <p>An item that cannot be serialised is replaced with a labelled barrier rather than aborting the
 * whole snapshot, so one broken item never costs the administrator the rest of the inventory.
 */
public final class InventorySerializer {

    public static final int PLAYER_INV_SIZE = 41;

    private static final String ERROR_CODE_PREFIX = "ERR-";
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private static Messages messages;

    private final Logger logger;
    private final boolean includeEnderChest;

    /** Supplies the message bundle used for placeholder items and log lines. */
    public static void setMessages(Messages bundle) {
        messages = bundle;
    }

    private static String msg(String key, Object... replacements) {
        return messages != null ? messages.get(key, replacements) : key;
    }

    public InventorySerializer(Logger logger, boolean includeEnderChest) {
        this.logger = logger;
        this.includeEnderChest = includeEnderChest;
    }

    public String serialize(Player player) {
        ItemStack[] items = new ItemStack[PLAYER_INV_SIZE];
        PlayerInventory inv = player.getInventory();


        for (int i = 0; i < 36; i++) {
            items[i] = inv.getItem(i);
        }


        ItemStack[] armor = inv.getArmorContents();
        for (int i = 0; i < 4; i++) {
            items[36 + i] = i < armor.length ? armor[i] : null;
        }


        items[40] = inv.getItemInOffHand();

        ItemStack[] processedItems = new ItemStack[PLAYER_INV_SIZE];
        ByteArrayOutputStream tempBuffer = new ByteArrayOutputStream();
        for (int i = 0; i < PLAYER_INV_SIZE; i++) {
            ItemStack item = items[i];
            if (item == null || item.getType() == Material.AIR) {
                processedItems[i] = null;
                continue;
            }
            try {
                tempBuffer.reset();
                try (BukkitObjectOutputStream testOut = new BukkitObjectOutputStream(tempBuffer)) {
                    testOut.writeObject(item);
                }
                processedItems[i] = item;
            } catch (Throwable t) {
                String errId = "ERR-" + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
                logger.warning(msg("console.serializer-item-failed", "slot", i, "code", errId, "error", t.getMessage()));

                ItemStack barrier = new ItemStack(Material.BARRIER, item.getAmount());
                ItemMeta meta = barrier.getItemMeta();
                if (meta != null) {
                    meta.setDisplayName(msg("serializer.error-snapshot"));
                    meta.setLore(Arrays.asList(
                        msg("serializer.error-item-type", "type", item.getType().name()),
                        msg("serializer.error-item-code", "code", errId),
                        msg("serializer.error-item-details")
                    ));
                    barrier.setItemMeta(meta);
                }
                processedItems[i] = barrier;
            }
        }

        String summaryStr = buildSummary(processedItems);

        String base64Str;
        try {
            base64Str = serializeToBase64(processedItems);
        } catch (Throwable t) {
            String errId = "ERR-" + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
            logger.severe(msg("console.serializer-base64-failed", "code", errId, "error", t.getMessage()));

            Map<String, Object> errJson = new LinkedHashMap<>();
            errJson.put("invlog_format_version", 2);
            errJson.put("status", "FAILED");
            errJson.put("error_message", errId);
            return GSON.toJson(errJson);
        }

        String enderBase64 = "";
        String enderSummary = "";
        if (includeEnderChest) {
            ItemStack[] enderContents = player.getEnderChest().getContents();
            ItemStack[] processedEnder = new ItemStack[27];
            for (int i = 0; i < 27; i++) {
                ItemStack item = i < enderContents.length ? enderContents[i] : null;
                if (item == null || item.getType() == Material.AIR) {
                    processedEnder[i] = null;
                    continue;
                }
                try {
                    tempBuffer.reset();
                    try (BukkitObjectOutputStream testOut = new BukkitObjectOutputStream(tempBuffer)) {
                        testOut.writeObject(item);
                    }
                    processedEnder[i] = item;
                } catch (Throwable t) {
                    String errId = "ERR-" + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
                    logger.warning(msg("console.serializer-ender-item-failed", "slot", i, "code", errId, "error", t.getMessage()));

                    ItemStack barrier = new ItemStack(Material.BARRIER, item.getAmount());
                    ItemMeta meta = barrier.getItemMeta();
                    if (meta != null) {
                        meta.setDisplayName(msg("serializer.error-snapshot"));
                        meta.setLore(Arrays.asList(
                            msg("serializer.error-item-type", "type", item.getType().name()),
                            msg("serializer.error-item-code", "code", errId),
                            msg("serializer.error-item-details")
                        ));
                        barrier.setItemMeta(meta);
                    }
                    processedEnder[i] = barrier;
                }
            }
            enderSummary = buildSummary(processedEnder);
            try {
                enderBase64 = serializeToBase64(processedEnder);
            } catch (Throwable t) {
                logger.severe(msg("console.serializer-ender-base64-failed", "error", t.getMessage()));
            }
        }

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("invlog_format_version", 2);

        boolean hasBarriers = summaryStr.contains("BARRIER(error:") || enderSummary.contains("BARRIER(error:");
        root.put("status", hasBarriers ? "PARTIAL" : "OK");
        root.put("summary", summaryStr);
        root.put("base64", base64Str);

        if (includeEnderChest) {
            root.put("ender_chest_summary", enderSummary);
            root.put("ender_chest_base64", enderBase64);
        }

        return GSON.toJson(root);
    }

    @SuppressWarnings("unchecked")
    public static ItemStack[] deserialize(String json, Logger logger, InventoryHistoryGUI.HistoryHolder holder) {
        ItemStack[] result = new ItemStack[PLAYER_INV_SIZE];
        if (json == null || json.isEmpty()) {
            return result;
        }
        try {
            Map<String, Object> root = GSON.fromJson(json, Map.class);


            if (root.containsKey("error_message") || "FAILED".equals(root.get("status"))) {
                String errMsg = root.containsKey("error_message") ? (String) root.get("error_message") : "UNKNOWN";
                logger.severe(msg("console.snapshot-corrupt", "error", errMsg));
                if (holder != null) {
                    holder.setLoadError(true);
                }
                Arrays.fill(result, createErrorBarrierItem(errMsg, msg("serializer.snapshot-failure")));
                return result;
            }

            if (root.containsKey("base64")) {

                String base64 = (String) root.get("base64");
                if (base64 == null || base64.isEmpty()) {
                    return result;
                }
                try {
                    return deserializeFromBase64(base64);
                } catch (Throwable t) {
                    logger.severe(msg("console.deserialize-failed", "error", t.getMessage()));
                    if (holder != null) {
                        holder.setLoadError(true);
                    }
                    Arrays.fill(result, createErrorBarrierItem("ERR-DESERIALIZATION", t.getMessage()));
                    return result;
                }
            } else if (root.containsKey("main")) {

                List<Object> main = (List<Object>) root.get("main");
                if (main != null) {
                    for (int i = 0; i < main.size(); i++) {
                        Map<String, Object> itemMap = (Map<String, Object>) main.get(i);
                        if (itemMap == null) continue;
                        int slot = extractSlot(itemMap, i, 35, logger);
                        result[slot] = mapToItem(itemMap, logger);
                    }
                }
                List<Object> armor = (List<Object>) root.get("armor");
                if (armor != null) {
                    for (int i = 0; i < armor.size(); i++) {
                        Map<String, Object> itemMap = (Map<String, Object>) armor.get(i);
                        if (itemMap == null) continue;
                        int slot = extractSlot(itemMap, i, 3, logger);
                        result[36 + slot] = mapToItem(itemMap, logger);
                    }
                }
                Object offhand = root.get("offhand");
                if (offhand instanceof Map) {
                    result[40] = mapToItem((Map<String, Object>) offhand, logger);
                }
                return result;
            }
        } catch (Throwable t) {
            logger.severe(msg("console.deserialize-critical", "error", t.getMessage()));
            if (holder != null) {
                holder.setLoadError(true);
            }
            Arrays.fill(result, createErrorBarrierItem("ERR-CRITICAL", t.getMessage()));
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    public static ItemStack[] deserializeEnderChest(String json, Logger logger, InventoryHistoryGUI.HistoryHolder holder) {
        ItemStack[] result = new ItemStack[27];
        if (json == null || json.isEmpty()) {
            return result;
        }
        try {
            Map<String, Object> root = GSON.fromJson(json, Map.class);
            if (root.containsKey("ender_chest_base64")) {
                String base64 = (String) root.get("ender_chest_base64");
                if (base64 != null && !base64.isEmpty()) {
                    return deserializeFromBase64(base64);
                }
            } else if (root.containsKey("ender_chest")) {
                List<Object> ender = (List<Object>) root.get("ender_chest");
                if (ender != null) {
                    for (int i = 0; i < ender.size(); i++) {
                        Map<String, Object> itemMap = (Map<String, Object>) ender.get(i);
                        if (itemMap == null) continue;
                        int slot = extractSlot(itemMap, i, 26, logger);
                        result[slot] = mapToItem(itemMap, logger);
                    }
                }
            }
        } catch (Throwable t) {
            logger.severe(msg("console.deserialize-ender-failed", "error", t.getMessage()));
            if (holder != null) {
                holder.setLoadError(true);
            }
            Arrays.fill(result, createErrorBarrierItem("ERR-ENDER-DESERIALIZE", t.getMessage()));
        }
        return result;
    }

    private String buildSummary(ItemStack[] items) {
        Map<String, Integer> aggregated = new TreeMap<>();
        for (ItemStack item : items) {
            if (item == null || item.getType() == Material.AIR) {
                continue;
            }
            String itemDesc = getItemDescription(item);
            aggregated.put(itemDesc, aggregated.getOrDefault(itemDesc, 0) + item.getAmount());
        }

        if (aggregated.isEmpty()) {
            return "EMPTY";
        }

        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> entry : aggregated.entrySet()) {
            String nextEntry = entry.getKey() + " x" + entry.getValue();

            int potentialLength = sb.length() + nextEntry.length() + (sb.length() > 0 ? 2 : 0) + 5;
            if (potentialLength > 4000) {
                sb.append(", ...");
                break;
            }
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(nextEntry);
        }
        return sb.toString();
    }

    private String getItemDescription(ItemStack item) {
        String baseName = item.getType().name();

        if (item.hasItemMeta()) {
            ItemMeta meta = item.getItemMeta();
            if (meta != null) {
                boolean hasPdc = !meta.getPersistentDataContainer().isEmpty();

                if (meta instanceof PotionMeta) {
                    PotionMeta potionMeta = (PotionMeta) meta;
                    try {
                        PotionData data = potionMeta.getBasePotionData();
                        String type = data.getType().name();
                        boolean upgraded = data.isUpgraded();
                        boolean extended = data.isExtended();

                        List<String> customEffects = new ArrayList<>();
                        if (potionMeta.hasCustomEffects()) {
                            for (PotionEffect effect : potionMeta.getCustomEffects()) {
                                customEffects.add(effect.getType().getName() + ":" + (effect.getAmplifier() + 1) + ":" + effect.getDuration());
                            }
                        }

                        String customStr = customEffects.isEmpty() ? "" : ",effects:[" + String.join(",", customEffects) + "]";
                        baseName += "(type:" + type + ",upgraded:" + upgraded + ",extended:" + extended + customStr + ")";
                    } catch (Throwable ignore) {
                        baseName += "(type:UNKNOWN)";
                    }
                } else if (meta instanceof EnchantmentStorageMeta) {
                    EnchantmentStorageMeta bookMeta = (EnchantmentStorageMeta) meta;
                    if (bookMeta.hasStoredEnchants()) {
                        List<String> charms = new ArrayList<>();
                        for (Map.Entry<Enchantment, Integer> e : bookMeta.getStoredEnchants().entrySet()) {
                            charms.add(e.getKey().getKey().getKey().toUpperCase(Locale.US) + ":" + e.getValue());
                        }
                        Collections.sort(charms);

                        if (charms.size() > 3) {
                            List<String> subset = new ArrayList<>(charms.subList(0, 3));
                            subset.add("...");
                            baseName += "(charms:[" + String.join(",", subset) + "])";
                        } else {
                            baseName += "(charms:[" + String.join(",", charms) + "])";
                        }
                    }
                } else if (baseName.equals("BARRIER")) {
                    String errCode = null;
                    if (meta.hasLore() && meta.getLore() != null) {
                        for (String line : meta.getLore()) {
                            int marker = line.indexOf(ERROR_CODE_PREFIX);
                            if (marker >= 0) {
                                errCode = line.substring(marker).trim();
                            }
                        }
                    }
                    if (errCode != null) {
                        baseName = "BARRIER(error:" + errCode + ")";
                    }
                }

                if (hasPdc) {
                    baseName += "[PDC]";
                }
            }
        }
        return baseName;
    }

    public static String serializeToBase64(ItemStack[] items) throws IOException {
        if (items == null || items.length == 0) {
            return "";
        }
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        try (GZIPOutputStream gzipStream = new GZIPOutputStream(outputStream);
             BukkitObjectOutputStream dataOutput = new BukkitObjectOutputStream(gzipStream)) {
            dataOutput.writeInt(items.length);
            for (ItemStack item : items) {
                dataOutput.writeObject(item);
            }
        }
        return Base64.getEncoder().encodeToString(outputStream.toByteArray());
    }

    public static ItemStack[] deserializeFromBase64(String base64) throws IOException, ClassNotFoundException {
        if (base64 == null || base64.isEmpty()) {
            return new ItemStack[0];
        }
        byte[] bytes = Base64.getDecoder().decode(base64);
        ByteArrayInputStream inputStream = new ByteArrayInputStream(bytes);
        try (GZIPInputStream gzipStream = new GZIPInputStream(inputStream);
             BukkitObjectInputStream dataInput = new BukkitObjectInputStream(gzipStream)) {
            int length = dataInput.readInt();
            ItemStack[] items = new ItemStack[length];
            for (int i = 0; i < length; i++) {
                items[i] = (ItemStack) dataInput.readObject();
            }
            return items;
        }
    }

    private static ItemStack createErrorBarrierItem(String errCode, String details) {
        ItemStack barrier = new ItemStack(Material.BARRIER);
        ItemMeta meta = barrier.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(msg("serializer.error-item"));
            String safeDetails = details.length() > 1000 ? details.substring(0, 1000) + "..." : details;
            meta.setLore(Arrays.asList(
                msg("serializer.error-snapshot-code", "code", errCode),
                msg("serializer.error-snapshot-details", "details", safeDetails)
            ));
            barrier.setItemMeta(meta);
        }
        return barrier;
    }

    @SuppressWarnings({"unchecked", "deprecation"})
    private static ItemStack mapToItem(Map<String, Object> data, Logger logger) {
        if (data == null) return null;
        String matKey = (String) data.get("material");
        if (matKey == null) return null;

        String matName = matKey.contains(":") ? matKey.substring(matKey.indexOf(':') + 1).toUpperCase(Locale.US) : matKey.toUpperCase(Locale.US);
        Material material = Material.getMaterial(matName);
        if (material == null || material.isAir()) return null;

        int amount = data.containsKey("amount") ? ((Number) data.get("amount")).intValue() : 1;
        ItemStack item = new ItemStack(material, amount);
        ItemMeta  meta = item.getItemMeta();
        if (meta == null) return item;

        if (data.containsKey("display_name")) meta.setDisplayName((String) data.get("display_name"));
        if (data.containsKey("lore"))         meta.setLore((List<String>) data.get("lore"));

        if (data.containsKey("enchantments")) {
            Map<String, Object> enchants = (Map<String, Object>) data.get("enchantments");
            for (Map.Entry<String, Object> e : enchants.entrySet()) {
                String encName = e.getKey().contains(":") ? e.getKey().substring(e.getKey().indexOf(':') + 1) : e.getKey();
                Enchantment ench = Enchantment.getByKey(NamespacedKey.minecraft(encName.toLowerCase(Locale.US)));
                if (ench != null) meta.addEnchant(ench, ((Number) e.getValue()).intValue(), true);
            }
        }

        if (data.containsKey("damage") && meta instanceof org.bukkit.inventory.meta.Damageable) {
            ((org.bukkit.inventory.meta.Damageable) meta).setDamage(((Number) data.get("damage")).intValue());
        }

        item.setItemMeta(meta);
        return item;
    }

    public static int extractSlot(Map<String, Object> map, int defaultSlot, int maxIndex, Logger logger) {
        if (map == null) return defaultSlot;

        Object value = null;
        String foundKey = null;
        for (String targetKey : new String[]{"slot", "index", "slotid", "slot_id"}) {
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(targetKey)) {
                    if (entry.getValue() != null) {
                        value = entry.getValue();
                        foundKey = entry.getKey();
                        break;
                    }
                }
            }
            if (value != null) break;
        }

        if (value == null) {
            return defaultSlot;
        }

        int slot;
        try {
            if (value instanceof Number) {
                slot = ((Number) value).intValue();
            } else if (value instanceof String) {
                slot = Integer.parseInt((String) value);
            } else {
                return defaultSlot;
            }
        } catch (NumberFormatException e) {
            if (logger != null) {
                logger.warning(msg("console.legacy-slot", "value", value, "key", foundKey, "fallback", defaultSlot));
            }
            return defaultSlot;
        }

        if (slot < 0 || slot > maxIndex) {
            return defaultSlot;
        }
        return slot;
    }
}
