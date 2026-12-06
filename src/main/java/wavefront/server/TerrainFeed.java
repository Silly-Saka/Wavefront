package wavefront.server;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sends players who have Wavefront the lie of the land past their own render distance, so a far
 * gunshot or explosion behind a hill bends over it (see wavefront.mc.FarTerrain). Players only
 * get the blocks of the chunks around them they have loaded; the server usually has more loaded
 * than that, out to its own view distance.
 *
 * For every chunk the server has loaded within {@code farTerrainRange} chunks of the player, it
 * sends the height of the ground (ignoring leaves) every 4 blocks: 16 heights a chunk, about 40
 * bytes. Nearest chunks first, at most {@link #CHUNKS_PER_SECOND} a second, and each chunk again
 * after {@link #RESEND_MILLIS} in case it was built on. Rides on chat messages like the limits,
 * sent only to players whose Wavefront has said hello, which take them in silently.
 *
 * Only on a dedicated server: in single player and on a LAN world the player's game shares the
 * server's loaded chunks already.
 */
public final class TerrainFeed {
    private TerrainFeed() {}

    public static final String KEY = "wavefront.server.terrain";
    private static final int CHUNKS_PER_SECOND = 64;
    private static final int CHUNKS_PER_MESSAGE = 64;
    private static final long RESEND_MILLIS = 300_000L;
    /** Chunks this close to the player are always loaded by the player's game too. */
    private static final int SKIP_NEAR = 2;
    private static final String DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz-_";

    /** For each player: the level they were fed for, and when each chunk was last sent. */
    private static final Map<UUID, Fed> FED = new ConcurrentHashMap<>();

    private static final class Fed {
        String level;
        final Map<Long, Long> sent = new HashMap<>();
        /** Where in the rings to carry on looking. */
        int next;
    }

    /** How many chunks are looked at for one player each second (the whole of 32 chunks' range takes 5 seconds). */
    private static final int LOOKED_AT_PER_SECOND = 900;
    private static int[] offsets;

    /** Every chunk offset out to the largest range, nearest ring first, as x and z in turn. */
    private static int[] offsets() {
        if (offsets != null) return offsets;
        int most = ServerSettings.MOST_TERRAIN_RANGE;
        int[] out = new int[2 * ((2 * most + 1) * (2 * most + 1) - (2 * SKIP_NEAR + 1) * (2 * SKIP_NEAR + 1))];
        int n = 0;
        for (int r = SKIP_NEAR + 1; r <= most; r++) {
            for (int i = -r; i <= r; i++) {
                out[n++] = i; out[n++] = -r;
                out[n++] = i; out[n++] = r;
                if (i != -r && i != r) {
                    out[n++] = -r; out[n++] = i;
                    out[n++] = r; out[n++] = i;
                }
            }
        }
        return offsets = out;
    }

    /** Once a second, on the server thread. */
    static void tick(MinecraftServer server, java.util.Set<UUID> haveIt) {
        ServerSettings s = WavefrontServer.settings();
        if (!s.farTerrain || s.farTerrainRange <= SKIP_NEAR || !server.isDedicatedServer()) {
            FED.clear();
            return;
        }
        FED.keySet().removeIf(id -> server.getPlayerList().getPlayer(id) == null || !haveIt.contains(id));
        long now = System.currentTimeMillis();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!haveIt.contains(player.getUUID())) continue;
            try {
                feed(player, s.farTerrainRange, now);
            } catch (Throwable t) {
                org.slf4j.LoggerFactory.getLogger("wavefront").debug("Wavefront: could not send terrain to {}", player.getName().getString(), t);
            }
        }
    }

    private static void feed(ServerPlayer player, int range, long now) {
        Level level = player.level();
        String dimension = String.valueOf(level.dimension());
        Fed fed = FED.computeIfAbsent(player.getUUID(), id -> new Fed());
        if (!dimension.equals(fed.level)) {
            fed.level = dimension;
            fed.sent.clear();
            fed.next = 0;
        }
        int atX = player.getBlockX() >> 4, atZ = player.getBlockZ() >> 4;
        Object source = level.getChunkSource(); // (always a ServerChunkCache; via Object so every Java version accepts the check)
        if (!(source instanceof net.minecraft.server.level.ServerChunkCache cache)) return;
        StringBuilder out = new StringBuilder();
        int inMessage = 0, sentNow = 0;
        // Ring by ring outwards, so the nearest hills arrive first; and only so many chunks looked
        // at each second, carrying on next second from where this one stopped. (Looking at every
        // chunk in range every second was 4,000 look-ups a player at 32 chunks, nearly all of them
        // for chunks already sent or not loaded.)
        int[] offsets = offsets();
        int inRange = (2 * range + 1) * (2 * range + 1) - (2 * SKIP_NEAR + 1) * (2 * SKIP_NEAR + 1);
        inRange = Math.min(inRange, offsets.length / 2);
        if (fed.next >= inRange) fed.next = 0;
        for (int looked = 0; looked < Math.min(LOOKED_AT_PER_SECOND, inRange) && sentNow < CHUNKS_PER_SECOND; looked++) {
            int at = fed.next;
            fed.next = at + 1 >= inRange ? 0 : at + 1;
            int cx = atX + offsets[at * 2], cz = atZ + offsets[at * 2 + 1];
            long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
            Long last = fed.sent.get(key);
            if (last != null && now - last < RESEND_MILLIS) continue;
            LevelChunk chunk = cache.getChunkNow(cx, cz);
            if (chunk == null) continue;
            fed.sent.put(key, now);
            if (inMessage > 0) out.append(';');
            out.append(Integer.toString(cx, 36)).append(',').append(Integer.toString(cz, 36)).append(',');
            for (int lz = 0; lz < 16; lz += 4) {
                for (int lx = 0; lx < 16; lx += 4) {
                    int h = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, lx + 2, lz + 2) + 1;
                    int v = Math.max(0, Math.min(4095, h + 2048));
                    out.append(DIGITS.charAt(v >> 6)).append(DIGITS.charAt(v & 63));
                }
            }
            inMessage++;
            sentNow++;
            if (inMessage >= CHUNKS_PER_MESSAGE) {
                send(player, dimension, out);
                out.setLength(0);
                inMessage = 0;
            }
        }
        if (inMessage > 0) send(player, dimension, out);
        // Forget chunks long out of range, so the list does not grow without end.
        if (fed.sent.size() > 4 * (2 * range + 1) * (2 * range + 1)) fed.sent.clear();
    }

    private static void send(ServerPlayer player, String dimension, StringBuilder chunks) {
        player.sendSystemMessage(Component.translatableWithFallback(KEY, "", dimension, chunks.toString()), false);
    }

    /** Reads one height out of a chunk's 32 characters (for the player's side). */
    public static int decode(CharSequence s, int at) {
        return (DIGITS.indexOf(s.charAt(at)) << 6 | DIGITS.indexOf(s.charAt(at + 1))) - 2048;
    }
}
