package at.esoren.vystormantixray;

import org.bukkit.plugin.java.JavaPlugin;

/** The plugin.yml main class; {@link FullMode} checks the Core version and world survey itself and stays off without them. */
public final class AntiXrayPlugin extends JavaPlugin {
    static final String MIN_CORE = "0.71.0";
    private Runnable stopFullMode;

    @Override public void onEnable() {
        FullMode full = new FullMode(this);
        stopFullMode = full::onDisable;
        full.onEnable();
    }

    @Override public void onDisable() {
        if (stopFullMode != null) {
            stopFullMode.run();
            stopFullMode = null;
        }
    }
}
