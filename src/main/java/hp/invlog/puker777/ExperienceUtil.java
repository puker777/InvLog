package hp.invlog.puker777;

/**
 * Converts between a player level plus bar progress and a total experience point count.
 *
 * <p>{@code Player.getTotalExperience()} is not stored in snapshots because Bukkit does not
 * recompute it when the level is changed with {@code setLevel}, so it lies for any player whose
 * levels were granted by a command. Level and progress are stored instead and the point total is
 * derived here.
 */
public final class ExperienceUtil {

    private ExperienceUtil() {
    }

    /** Points required to advance from {@code level} to the next one. */
    public static int expToNextLevel(int level) {
        if (level < 0)  return 7;
        if (level < 16) return 2 * level + 7;
        if (level < 31) return 5 * level - 38;
        return 9 * level - 158;
    }

    /** Total points accumulated when {@code level} is reached. */
    public static int expAtLevel(int level) {
        if (level <= 0)  return 0;
        if (level <= 16) return level * level + 6 * level;
        if (level <= 31) return (int) Math.round(2.5 * level * level - 40.5 * level + 360.0);
        return (int) Math.round(4.5 * level * level - 162.5 * level + 2220.0);
    }

    /**
     * Total points for a level and bar progress.
     *
     * @param progress bar fill between 0.0 and 1.0
     */
    public static int totalExp(int level, float progress) {
        int safeLevel = Math.max(0, level);
        float safeProgress = Math.min(1.0f, Math.max(0.0f, progress));
        return expAtLevel(safeLevel) + Math.round(safeProgress * expToNextLevel(safeLevel));
    }
}
