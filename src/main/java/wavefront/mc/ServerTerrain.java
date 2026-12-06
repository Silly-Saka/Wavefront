package wavefront.mc;

import net.minecraft.world.level.Level;
import wavefront.server.TerrainFeed;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The height of far ground as sent by a server running Wavefront (wavefront.server.TerrainFeed):
 * one height every 4 blocks for the chunks it has loaded around the player. Exact blocks, so
 * {@link FarTerrain} asks here before Distant Horizons. Forgotten on leaving the server or
 * changing dimension.
 */
public final class ServerTerrain {
    private ServerTerrain() {}

    /** Heights by 4-block cell. */
    private static final Map<Long, Short> heights = new ConcurrentHashMap<>();
    private static volatile String dimension;
    /** Kept within reason: a long trip across a big server would otherwise keep every chunk passed. */
    private static final int MOST_CELLS = 1_500_000;

    /** One message from the server: the dimension, then chunks as "x,z,heights" separated by ";". */
    static void accept(String forDimension, String chunks) {
        ServerLimits.sameConnection();
        if (!forDimension.equals(dimension)) {
            heights.clear();
            dimension = forDimension;
        }
        if (heights.size() > MOST_CELLS) heights.clear();
        for (String chunk : chunks.split(";")) {
            String[] part = chunk.split(",");
            if (part.length != 3 || part[2].length() != 32) continue;
            int cx = Integer.parseInt(part[0], 36), cz = Integer.parseInt(part[1], 36);
            int i = 0;
            for (int lz = 0; lz < 4; lz++) {
                for (int lx = 0; lx < 4; lx++) {
                    heights.put(key(cx * 4 + lx, cz * 4 + lz), (short) TerrainFeed.decode(part[2], i));
                    i += 2;
                }
            }
        }
    }

    /**
     * Whether the server has sent ground for this level. Asked once for a line of samples, so
     * the level's name is not built again for each of them.
     */
    static boolean readyFor(Level level) {
        if (heights.isEmpty() || level == null) return false;
        ServerLimits.sameConnection();
        return String.valueOf(level.dimension()).equals(dimension);
    }

    /** The ground height at x, z, or NaN if the server has not sent it. Only after {@link #readyFor} said yes. */
    static double heightAt(int x, int z) {
        Short h = heights.get(key(Math.floorDiv(x, 4), Math.floorDiv(z, 4)));
        return h == null ? Double.NaN : h;
    }

    private static long key(int cellX, int cellZ) {
        return ((long) cellX << 32) ^ (cellZ & 0xffffffffL);
    }

    /** The player has left that server (called by ServerLimits). */
    static void forget() {
        heights.clear();
        dimension = null;
    }
}
