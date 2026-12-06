package wavefront.mc;

import com.redsmods.wavefront.config.Config;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import wavefront.server.WavefrontServer;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;

/**
 * The player's side of serverCalculations: the answers a server running Wavefront sends for the
 * sounds it sends (see wavefront.server.ServerCalculations). A sound starts with the game's own
 * answer; each time it is looked at again while playing, an answer from the server for it is used
 * instead, so it glides to the server's. Answers are kept while the listener stays near where the
 * server worked them out.
 */
public final class ServerSolves {
    private ServerSolves() {}

    private record Kept(SolvedCode.Entry entry, long at) {}

    private static final Deque<Kept> kept = new ArrayDeque<>();
    private static final long KEEP_NANOS = 10_000_000_000L;
    private static final int MOST = 1024;
    /** How near the sound must be to where the server's answer was for (blocks): sounds tied to a moving mob drift a little. */
    private static final double SAME_SOURCE_SQ = 1.0;
    /** How far the listener may have moved since the server worked it out (blocks). */
    private static final double SAME_LISTENER_SQ = 2.0 * 2.0;

    private static volatile boolean offered;
    private static volatile Boolean told;
    private static volatile Object connection;

    /** The server said whether it offers to work out sounds. */
    static void offered(boolean on) {
        sameConnection();
        offered = on;
        tell();
    }

    /** Whether the server this player is on runs Wavefront and offers to work out sounds (for the settings screen). */
    public static boolean offeredHere() {
        sameConnection();
        return offered;
    }

    /** One message of answers from the server. */
    static void accept(String entries) {
        sameConnection();
        long now = System.nanoTime();
        synchronized (kept) {
            for (String one : entries.split(";")) {
                try {
                    SolvedCode.Entry e = SolvedCode.read(one);
                    if (e != null) kept.addLast(new Kept(e, now));
                } catch (RuntimeException bad) {
                    // skip it
                }
            }
            while (kept.size() > MOST) kept.removeFirst();
        }
    }

    /** The server's answer for a sound from here, heard from there, or null. */
    public static AcousticSolver.Solved find(Vec3 source, Vec3 listener) {
        if (!offered) return null;
        boolean want = Config.getInstance().serverCalculations;
        if (told == null || told != want) tell();
        if (!want) return null;
        long now = System.nanoTime();
        AcousticSolver.Solved best = null;
        double bestSq = SAME_SOURCE_SQ;
        synchronized (kept) {
            while (!kept.isEmpty() && now - kept.peekFirst().at() > KEEP_NANOS) kept.removeFirst();
            for (Iterator<Kept> it = kept.descendingIterator(); it.hasNext(); ) {
                SolvedCode.Entry e = it.next().entry();
                double d = e.source().distanceToSqr(source);
                if (d < bestSq && e.listener().distanceToSqr(listener) < SAME_LISTENER_SQ) {
                    best = e.solved();
                    bestSq = d;
                }
            }
        }
        return best;
    }

    /** Tells the server whether this player wants its answers, when that changes. */
    private static void tell() {
        if (!offered) return;
        boolean want = Config.getInstance().serverCalculations;
        if (told != null && told == want) return;
        told = want;
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            try {
                if (mc.getConnection() != null) mc.getConnection().sendCommand(WavefrontServer.HELLO + " calculations " + (want ? "on" : "off"));
            } catch (Throwable ignored) {
                // the server keeps its own answers to itself
            }
        });
    }

    private static void sameConnection() {
        Object now = Minecraft.getInstance().getConnection();
        if (now != connection) {
            connection = now;
            offered = false;
            told = null;
            synchronized (kept) {
                kept.clear();
            }
        }
    }
}
