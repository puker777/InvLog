# InvLogger

**English** · [Русский](README.ru.md)

Inventory snapshot logging and restore for Paper and Spigot servers.

InvLogger records what a player was carrying at the moments that matter — join, quit, death, kill — and gives administrators a chest interface to browse those snapshots, diff them against each other, and hand any of them back.

- **Works out of the box.** SQLite by default, no database to set up. Switch to MySQL when several servers should share one history.
- **Nothing is thrown away on a bad item.** An item that fails to serialise becomes a labelled barrier with an error code instead of costing you the rest of the inventory.
- **Restores are announced.** A cancellable event fires before anything is written to the player, so anti-duplication systems can re-stamp the items first.

---

## Installation

1. Drop `InvLogger-2.0.0.jar` into `plugins/`.
2. Start the server. `plugins/InvLogger/` is created with `config.yml`, `messages.yml` and `messages_en.yml`.
3. That is it — SQLite needs no further setup.

Requires Java 17 and a Paper or Spigot server on 1.16 or newer.

## Commands

| Command | Permission | What it does |
| --- | --- | --- |
| `/invlog <player>` | `invlog.use` | Opens the snapshot history for that player |
| `/invlog reload` | `invlog.reload` | Reloads `config.yml` and `messages.yml` |
| `/invlog status` | `invlog.reload` | Shows the storage backend, queue size and server id |
| `/invlog wipe` | `invlog.wipe` | Deletes **every** snapshot, after a 15 second confirmation |

All permissions default to operators.

## Using the history

Pick a snapshot to see exactly what the player was holding, including armour, offhand and optionally the ender chest.

**Compare** puts the snapshot side by side with the one before it. Items that appeared are marked, items that vanished are marked, and items that merely changed get a per-property breakdown: amount, durability, name, lore, enchantments, potion effects and NBT/PDC tags. PDC keys that churn on their own — session ids, sync timestamps — are filtered out through `ignored-pdc-keys` so they do not drown the diff.

**Restore** replaces the player's inventory with the snapshot after a confirmation screen. The player must be online.

**Restoring experience only** is a separate action on the same button: **middle click**, or **Shift + left/right click**. A normal click still restores items, so experience is never returned by accident. Snapshots taken before this feature existed carry no experience data and the plugin says so instead of zeroing the player's levels.

## Configuration

```yaml
storage:
  type: sqlite          # or: mysql
  sqlite:
    file: "invlogger.db"
  mysql:
    host: "localhost"
    port: 3306
    database: "invlogger"
    username: "root"
    password: ""
```

Other keys worth knowing:

| Key | Default | Meaning |
| --- | --- | --- |
| `server-name` | `""` | Written into every snapshot. Leave empty to detect it from `INVLOGGER_SERVER_NAME`, then `server.properties`, then the server directory |
| `purge-older-than-days` | `30` | Snapshots older than this are removed automatically. `0` disables rotation |
| `history-limit` | `200` | How many snapshots the GUI loads per player |
| `join-log-delay-ticks` | `20` | Delay before the join snapshot, so cross-server sync plugins finish loading first |
| `log-ender-chest` | all `true` | Whether the ender chest is included, per event type |

### Language

`messages.yml` ships in Russian. For English, copy `messages_en.yml` over it and run `/invlog reload`. Every string is a key with `{placeholders}`; missing keys fall back to the built-in defaults, so a partial file is safe.

### MySQL note

The JDBC driver is not bundled. Paper and Spigot on 1.16 ship a MySQL driver already; on newer builds that dropped it, add one to the server. SQLite needs nothing — its driver is inside the jar.

## Hooking into restores

Anti-duplication systems usually stamp every item with an identifier and delete any item whose identifier is already in use. An item coming out of a snapshot still carries the identifier it had when the snapshot was taken, so without a hook it gets deleted the moment it is handed back.

`InventoryRestoreEvent` fires on the main thread before anything is written to the player. The item array is the live one, so editing it in place is enough:

```java
@EventHandler
public void onRestore(InventoryRestoreEvent event) {
    if (event.getType() == InventoryRestoreEvent.Type.EXPERIENCE) {
        return;
    }
    for (ItemStack item : event.getItems()) {
        if (item != null && item.getType() != Material.AIR) {
            myAntiDupe.assignNewKey(item);
        }
    }
}
```

`event.setCancelled(true)` aborts the restore. For `Type.EXPERIENCE` the item array is empty — read `getExpLevel()` and `getExpProgress()` instead.

## How it behaves under load

Snapshots are captured synchronously — they have to be, the inventory is only valid on the main thread — but everything after that is off it. Entries queue up and flush in batches once a second.

A failed batch is retried up to three times. Entries that still fail land in `failed_logs.json` and are imported on the next start, so a database outage costs you nothing. On shutdown the queue is flushed synchronously before the pool closes.

Every restore is written to `restores.log` alongside the console, recording which administrator restored what, for whom, and from which snapshot.

## Building

```bash
mvn clean package
```

The jar lands in `target/InvLogger-2.0.0.jar`. It is around 13 MB because the SQLite driver bundles native libraries for every platform.

## License

MIT — see [LICENSE](LICENSE).
