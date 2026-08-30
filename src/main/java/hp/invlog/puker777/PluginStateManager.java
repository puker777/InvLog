package hp.invlog.puker777;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Thread safe flags shared between the main thread and the database workers.
 */
public final class PluginStateManager {

    private final AtomicBoolean wiping = new AtomicBoolean(false);
    private final AtomicBoolean purging = new AtomicBoolean(false);
    private final AtomicBoolean batchRunning = new AtomicBoolean(false);

    public boolean isWiping() {
        return wiping.get();
    }

    public void setWiping(boolean value) {
        wiping.set(value);
    }

    public boolean isPurging() {
        return purging.get();
    }

    public boolean setPurging(boolean expected, boolean value) {
        return purging.compareAndSet(expected, value);
    }

    public void setPurging(boolean value) {
        purging.set(value);
    }

    public boolean isBatchRunning() {
        return batchRunning.get();
    }

    public boolean setBatchRunning(boolean expected, boolean value) {
        return batchRunning.compareAndSet(expected, value);
    }

    public void setBatchRunning(boolean value) {
        batchRunning.set(value);
    }
}
