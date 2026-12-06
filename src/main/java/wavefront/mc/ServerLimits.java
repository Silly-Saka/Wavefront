package wavefront.mc;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import wavefront.server.WavefrontServer;

/**
 * What a server running Wavefront allows (see wavefront.server.WavefrontServer). It says so in
 * ordinary chat messages marked with Wavefront's own translation keys; those are taken in here
 * and never shown. On a server without Wavefront, or in single player, there are no limits
 * beyond the mod's own.
 */
public final class ServerLimits {
    private ServerLimits() {}

    /** The most Sound Dot Amount the server allows; above any amount the settings offer if it said nothing. */
    private static volatile float dots = Float.MAX_VALUE;
    /** Whether the server allows the sound-path and bass-field views. */
    private static volatile boolean paths = false;
    /** Whether a server running Wavefront has said anything on this connection. */
    private static volatile boolean heard = false;
    private static volatile Object connection;

    /**
     * Called for every chat message the server sends (on whichever thread receives it). Returns
     * true if it was one of Wavefront's own, to be taken in and not shown.
     */
    public static boolean accept(Component message) {
        try {
            if (message == null || !(message.getContents() instanceof TranslatableContents t)) return false;
            String key = t.getKey();
            if (WavefrontServer.NOTICE_KEY.equals(key)) return true; // "get Wavefront": this player has it
            if (WavefrontServer.SOLVED_KEY.equals(key)) {
                Object[] args = t.getArgs();
                if (args.length >= 1) ServerSolves.accept(text(args[0]));
                return true;
            }
            if (WavefrontServer.TERRAIN_KEY.equals(key)) {
                Object[] args = t.getArgs();
                if (args.length >= 2) ServerTerrain.accept(text(args[0]), text(args[1]));
                return true;
            }
            if (!WavefrontServer.LIMITS_KEY.equals(key)) return false;
            sameConnection();
            for (Object arg : t.getArgs()) {
                String a = text(arg);
                if (a.startsWith("dots=")) dots = Math.max(0f, Float.parseFloat(a.substring(5)));
                else if (a.startsWith("paths=")) paths = Boolean.parseBoolean(a.substring(6));
                else if (a.startsWith("calc=")) ServerSolves.offered(Boolean.parseBoolean(a.substring(5)));
            }
            if (!heard) sayHello();
            heard = true;
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String text(Object arg) {
        return arg instanceof Component c ? c.getString() : String.valueOf(arg);
    }

    /** Tells the server this player has Wavefront (it may require it), once per connection. */
    private static void sayHello() {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            try {
                if (mc.getConnection() != null) mc.getConnection().sendCommand(WavefrontServer.HELLO + " hello");
            } catch (Throwable ignored) {
                // the server simply does not hear from this player's Wavefront
            }
        });
    }

    /**
     * Forgets what an earlier server said, once the player is somewhere else: the limits here,
     * the far ground it sent (ServerTerrain) and its worked-out sounds (ServerSolves). The one
     * place that watches for the connection changing.
     */
    static void sameConnection() {
        Object now = Minecraft.getInstance().getConnection();
        if (now != connection) {
            connection = now;
            dots = Float.MAX_VALUE;
            paths = false;
            heard = false;
            ServerTerrain.forget();
            ServerSolves.forget();
        }
    }

    /** The Sound Dot Amount to use, given the player's own. */
    public static float dots(float own) {
        sameConnection();
        return Math.min(own, dots);
    }

    /** Whether the server running Wavefront allows the sound-path and bass-field views. */
    public static boolean pathsAllowed() {
        sameConnection();
        return heard && paths;
    }
}
