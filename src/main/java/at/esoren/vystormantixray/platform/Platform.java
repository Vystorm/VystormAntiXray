package at.esoren.vystormantixray.platform;

import org.bukkit.Bukkit;

/**
 * Which servers this version runs on: Paper, Purpur and Spigot 26.2 and newer 26.x (26.4 since 0.4.2). Everything else
 * keeps the plugin off. Passing this check only means "worth trying": the startup self-test with a real chunk (the
 * server's own codec writes and reads it) decides, so a later 26.x that changes the chunk format turns it off by itself.
 */
public final class Platform {
    private Platform() {}

    /** The server families this plugin tells apart. */
    public enum Kind { PAPER, SPIGOT, OTHER }

    /** The line that names what is supported (part of every "stays off" reason). */
    public static final String SUPPORTED = "this version runs on Paper, Purpur and Spigot 26.2 and newer 26.x only";

    /** The Minecraft version of the server ("26.3", "26.2.1", "1.20.6" ...). */
    static String minecraft() {
        String v = Bukkit.getBukkitVersion(); // e.g. 26.3-R0.1-SNAPSHOT
        int dash = v.indexOf('-');
        return dash > 0 ? v.substring(0, dash) : v;
    }

    static boolean present(String className) {
        try { Class.forName(className, false, Platform.class.getClassLoader()); return true; }
        catch (ClassNotFoundException | LinkageError e) { return false; }
    }

    /** Paper (and its forks such as Purpur), Spigot, or something else. */
    static Kind kind() {
        if (present("io.papermc.paper.configuration.Configuration") || present("com.destroystokyo.paper.PaperConfig")) return Kind.PAPER;
        if (present("org.spigotmc.SpigotConfig")) return Kind.SPIGOT;
        return Kind.OTHER;
    }

    /** Null when supported, otherwise why the plugin stays off (one line for the log). */
    public static String check() { return check(kind(), Bukkit.getName(), minecraft()); }

    /** The decision itself (tested without a server). */
    static String check(Kind kind, String serverName, String mc) {
        boolean version = supportedVersion(mc);
        if (kind == Kind.OTHER) return SUPPORTED + " (server: " + serverName + " " + mc + ").";
        if (!version) return SUPPORTED + "; Minecraft " + mc + " is not supported (server: " + serverName + " " + mc + ").";
        return null;
    }

    /** 26.2 and every later 26.x ("26.2", "26.3.1", "26.4" ...); not 1.x, not 27. The self-test guards the format. */
    static boolean supportedVersion(String mc) {
        String[] parts = mc.split("[.]");
        if (parts.length < 2 || !parts[0].equals("26")) return false;
        try { return Integer.parseInt(parts[1]) >= 2; } catch (NumberFormatException notANumber) { return false; }
    }

    public static String describe() {
        String name = Bukkit.getName();
        if (kind() == Kind.SPIGOT && !name.toLowerCase(java.util.Locale.ROOT).contains("spigot")) name += " (Spigot)";
        return name + " " + minecraft();
    }
}
