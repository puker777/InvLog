package hp.invlog.puker777.api;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.ItemStack;

/**
 * Fired on the main thread right before restored data is handed to a player,
 * and always before anything is written to the player.
 *
 * <p>The {@link #getItems()} array is the live array that will be applied, so
 * listeners may edit it in place. This is the hook for anti-duplication systems
 * that track per-item identifiers: an item coming out of a snapshot still
 * carries the identifier it had when the snapshot was taken, and such a system
 * will usually treat it as a duplicate and delete it. Re-stamping each item here
 * prevents that.
 *
 * <p>For {@link Type#EXPERIENCE} the item array is empty; inspect
 * {@link #getExpLevel()} and {@link #getExpProgress()} instead.
 *
 * <p>Cancelling the event aborts the restore.
 */
public class InventoryRestoreEvent extends Event implements Cancellable {

    /** What is being restored. */
    public enum Type {
        INVENTORY,
        ENDER_CHEST,
        EXPERIENCE
    }

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player target;
    private final Player admin;
    private final Type type;
    private final ItemStack[] items;
    private final int expLevel;
    private final float expProgress;

    private boolean cancelled;

    public InventoryRestoreEvent(Player target, Player admin, Type type, ItemStack[] items,
                                 int expLevel, float expProgress) {
        this.target = target;
        this.admin = admin;
        this.type = type;
        this.items = items;
        this.expLevel = expLevel;
        this.expProgress = expProgress;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }

    /** The player receiving the restored data. */
    public Player getTarget() {
        return target;
    }

    /** The administrator who triggered the restore. */
    public Player getAdmin() {
        return admin;
    }

    public Type getType() {
        return type;
    }

    /**
     * The items about to be written, mutable in place.
     * Empty for {@link Type#EXPERIENCE}. May contain nulls for empty slots.
     */
    public ItemStack[] getItems() {
        return items;
    }

    /** Level about to be applied; meaningful only for {@link Type#EXPERIENCE}. */
    public int getExpLevel() {
        return expLevel;
    }

    /** Bar progress about to be applied; meaningful only for {@link Type#EXPERIENCE}. */
    public float getExpProgress() {
        return expProgress;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancelled) {
        this.cancelled = cancelled;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }
}
