package at.esoren.vystormantixray.integration;

import at.esoren.vystormantixray.FullMode;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

/**
 * Other plugins and server settings that touch the same packets, named in /antixray status (see the README).
 * Server thread. Internal, not API.
 */
public final class Compat {
    private Compat() {}

    static final String[] OTHER_ANTI_XRAY = {"Orebfuscator", "RayTraceAntiXray", "AntiXray", "XRayHunter", "Hidden-Ores"};

    public static String paperState(String controller) {
        if (controller == null || controller.equals("unknown")) return "paper-unknown";
        if (controller.contains("AntiXray")) return "paper-on";
        return controller.equals("none") || controller.equals("ChunkPacketBlockController") ? "paper-off" : "paper-unknown";
    }

    public static String conflicts(FullMode plugin) {
        List<String> out = new ArrayList<>();
        for (String name : OTHER_ANTI_XRAY) if (on(name)) out.add(name);
        for (World world : Bukkit.getWorlds()) if (plugin.settings().protects(world.getName())
                && paperState(plugin.paperAntiXray(world)).equals("paper-on"))
            out.add("Paper anticheat.anti-xray (" + world.getName() + ")");
        return String.join(", ", out);
    }

    public static String integrations(FullMode plugin, org.bukkit.command.CommandSender sender) {
        List<String> out = new ArrayList<>();
        if (on("ProtocolLib")) out.add(plugin.lang().plain(sender, "compat-protocol"));
        if (on("ViaVersion")) out.add(plugin.lang().plain(sender, "compat-via"));
        if (on("FastAsyncWorldEdit")) out.add(plugin.lang().plain(sender, "compat-edits", "plugin", "FastAsyncWorldEdit"));
        else if (on("WorldEdit")) out.add(plugin.lang().plain(sender, "compat-edits", "plugin", "WorldEdit"));
        if (on("Chunky")) out.add(plugin.lang().plain(sender, "compat-chunky"));
        return String.join(", ", out);
    }

    private static boolean on(String name) {
        Plugin p = Bukkit.getPluginManager().getPlugin(name);
        return p != null && p.isEnabled();
    }
}
