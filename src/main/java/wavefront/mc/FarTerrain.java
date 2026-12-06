package wavefront.mc;

import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import wavefront.acoustics.Ridge;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The lie of the land beyond the chunks the game has loaded, for sounds from far away.
 *
 * Past the render distance the game has no blocks at all, so a gun fired or a block blown up on
 * the far side of a hill would come straight through it as if over open ground. Where the
 * straight line to such a sound crosses ground that is not loaded, this looks up how high the
 * ground is, from a server running Wavefront (the chunks it has loaded, {@link ServerTerrain})
 * or else from a mod that keeps the distant terrain (Distant Horizons), and lets the
 * sound bend over any hills in the way ({@link Ridge}). The part of the line inside loaded chunks
 * is left to the usual block-by-block tracing.
 *
 * Heights are kept for a couple of minutes, every 4 blocks. Looking up heights the first time can
 * be slow, so each sound only waits a moment for them; the rest are looked up in the background
 * and are ready for the next sound from there.
 */
public final class FarTerrain {
    private FarTerrain() {}

    /** Somewhere to get the ground height of a column from. */
    public interface Ground {
        /**
         * The height of the top of the ground at x, z in that level, or NaN if nothing is known
         * there. Throws if it cannot be asked yet (a world still loading). May be slow.
         */
        double heightAt(Level level, int x, int z) throws Exception;
    }

    /** Heights are kept for columns this wide (blocks), and the line is sampled at least this often. */
    private static final int CELL = 4;
    /** Ground this close to either end is left out: the ground under the listener and under the source. */
    private static final double END_SKIP = 6.0;
    /** The most samples along one line. */
    private static final int MOST_SAMPLES = 160;
    /** Distant terrain is approximate: a hill has to clear the line by more than this to count, in blocks. */
    private static final double SLACK = 1.0;
    /** How long a sound may wait for heights that are not kept yet, in nanoseconds. */
    private static final long WAIT_NANOS = 1_500_000L;
    /** How long heights are kept, in milliseconds. */
    private static final long KEEP_MILLIS = 120_000L;

    private static final Map<Long, Float> heights = new ConcurrentHashMap<>();
    private static final Set<Long> asked = ConcurrentHashMap.newKeySet();
    private static volatile Level keptFor;
    private static volatile long keptSince;
    private static volatile Ground ground;
    private static volatile boolean looked;
    private static ExecutorService background;

    private static Ground source() {
        if (!looked) {
            synchronized (FarTerrain.class) {
                if (!looked) {
                    ground = DistantHorizons.ground();
                    looked = true;
                }
            }
        }
        return ground;
    }

    /**
     * What the hills beyond the loaded chunks do to a sound, or null when they do nothing (or
     * nothing is known about them).
     */
    public static Ridge.Crossing crossing(Level level, Vec3 listener, Vec3 source) {
        if (level == null) return null;
        Ground g = source(); // Distant Horizons, or null; a server running Wavefront may send heights too
        boolean fromServer = ServerTerrain.readyFor(level);
        if (g == null && !fromServer) return null; // nothing knows the far ground: the usual case, so stop before looking along the line
        double dx = source.x - listener.x, dz = source.z - listener.z;
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 2 * END_SKIP + CELL) return null;

        long now = System.currentTimeMillis();
        if (keptFor != level || now - keptSince > KEEP_MILLIS) {
            heights.clear();
            keptFor = level;
            keptSince = now;
        }

        int count = Math.min(MOST_SAMPLES, (int) (length / CELL));
        double step = length / (count + 1);
        double[] along = new double[count];
        double[] heightsHere = new double[count];
        long waitUntil = System.nanoTime() + WAIT_NANOS;
        int used = 0;
        for (int i = 1; i <= count; i++) {
            double t = i * step;
            if (t < END_SKIP || t > length - END_SKIP) continue;
            int x = (int) Math.floor(listener.x + dx * t / length);
            int z = (int) Math.floor(listener.z + dz * t / length);
            if (level.getChunkSource().hasChunk(x >> 4, z >> 4)) continue; // loaded: traced block by block
            double h = fromServer ? ServerTerrain.heightAt(x, z) : Double.NaN;
            if (Double.isNaN(h) && g != null) h = height(level, g, x, z, waitUntil);
            if (Double.isNaN(h)) continue;
            along[used] = t;
            heightsHere[used] = h - SLACK;
            used++;
        }
        if (used == 0) return null;
        return Ridge.over(length, listener.y, source.y, along, heightsHere, used);
    }

    private static long key(int x, int z) {
        return ((long) Math.floorDiv(x, CELL) << 32) ^ (Math.floorDiv(z, CELL) & 0xffffffffL);
    }

    /** A kept height, one looked up now if there is time, or NaN (and looked up in the background). */
    private static double height(Level level, Ground g, int x, int z, long waitUntil) {
        long k = key(x, z);
        Float kept = heights.get(k);
        if (kept != null) return kept;
        if (System.nanoTime() < waitUntil) {
            Double h = ask(level, g, x, z);
            if (h == null) return Double.NaN;
            heights.put(k, h.floatValue());
            return h;
        }
        if (asked.add(k)) {
            executor().execute(() -> {
                try {
                    Double h = ask(level, g, x, z);
                    if (h != null && keptFor == level) heights.put(k, h.floatValue());
                } finally {
                    asked.remove(k);
                }
            });
        }
        return Double.NaN;
    }

    /** The height (NaN where the terrain has no data), or null if it cannot be asked right now, so nothing is kept. */
    private static Double ask(Level level, Ground g, int x, int z) {
        try {
            int cx = Math.floorDiv(x, CELL) * CELL + CELL / 2, cz = Math.floorDiv(z, CELL) * CELL + CELL / 2;
            return g.heightAt(level, cx, cz);
        } catch (Throwable notReady) {
            return null;
        }
    }

    private static synchronized ExecutorService executor() {
        if (background == null) {
            background = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "Wavefront far terrain");
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            });
        }
        return background;
    }

    /** Finds Distant Horizons without loading any of its classes when it is not there. */
    private static final class DistantHorizons {
        static Ground ground() {
            try {
                Class.forName("com.seibel.distanthorizons.api.DhApi", false, FarTerrain.class.getClassLoader());
            } catch (Throwable notThere) {
                return null;
            }
            try {
                Object made = Class.forName("wavefront.mc.DhGround").getDeclaredConstructor().newInstance();
                org.slf4j.LoggerFactory.getLogger("wavefront").info("Wavefront: Distant Horizons found; far sounds will bend over the distant hills it keeps");
                return (Ground) made;
            } catch (Throwable t) {
                org.slf4j.LoggerFactory.getLogger("wavefront").warn("Wavefront: Distant Horizons is there but its terrain could not be read", t);
                return null;
            }
        }
    }
}
