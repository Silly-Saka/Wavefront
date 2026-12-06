package wavefront.server;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import wavefront.acoustics.StructureBorne;
import wavefront.mc.AcousticSolver;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The server working out sounds for players ({@code serverCalculations}). When the server sends a
 * player a sound, it also works out how that sound reaches them, with the same code their game
 * uses, and sends the answer after it. Their game plays the sound straight away with its own
 * answer and glides to the server's when it arrives, a moment later; for far sounds the time the
 * sound takes to travel covers the wait.
 *
 * That helps a player on a slow computer (the server's answer is at the quality of the server's
 * settings, whatever their own), and on a server where the server has more of the world loaded
 * than the players do.
 *
 * Only for players whose Wavefront asked for it (their "Let the Server Work Out Sounds" setting),
 * only for sounds whose whole surroundings the server has loaded (so working one out never makes
 * the server load or generate land), and only within {@code serverCalculationsBudget}
 * milliseconds of each tick: a sound past that is left to the player's own game.
 *
 * With {@code vanillaPlayers} on, players without Wavefront get the worked-out sound too, as an
 * ordinary sound moved, made quieter, delayed and echoed (see {@link VanillaSound}).
 *
 * Done on the server thread, since the world can only be read safely from there.
 */
public final class ServerCalculations {
    private ServerCalculations() {}

    public static final String KEY = "wavefront.server.solved";
    /** Blocks around the line from sound to player that must be loaded: the search for ways round goes at most 16 to the side. */
    private static final int MARGIN = 24;
    /** The longest a single sound may take, in milliseconds. */
    private static final double MOST_PER_SOUND_MS = 6.0;

    /** Players whose Wavefront asked the server to work out their sounds. */
    static final Set<UUID> WANTED = ConcurrentHashMap.newKeySet();
    /** True once a sound has gone through the hook (see SoundBroadcastMixin): shows the hook works on this server. */
    public static volatile boolean hookSeen;

    private static long windowStart;
    private static long spentInWindow;
    private static final Map<UUID, StringBuilder> outgoing = new HashMap<>();
    private static boolean flushQueued;
    private static boolean configLoaded;

    /** Counters for /wavefront show. */
    static long solved, vanillaSolved, skippedBudget, skippedUnloaded;

    /**
     * Called (on the server thread) for everything the server sends to the players near a spot,
     * in place of the game's own sending. Returns true if it sent the packet to everyone itself
     * (with vanillaPlayers on), false to let the game send it as usual.
     */
    public static boolean broadcast(MinecraftServer server, Player except, double x, double y, double z, double radius,
                                    ResourceKey<Level> dimension, Packet<?> packet) {
        if (!(packet instanceof ClientboundSoundPacket) && !(packet instanceof ClientboundSoundEntityPacket)) return false;
        hookSeen = true;
        if (server == null || !server.isDedicatedServer()) return false;
        ServerSettings s = WavefrontServer.settings();
        boolean forWavefront = s.serverCalculations && !WANTED.isEmpty();
        if (!forWavefront && !s.vanillaPlayers) return false;
        ServerLevel level = server.getLevel(dimension);
        if (level == null) return false;
        double coupling = StructureBorne.coupling(soundName(packet));
        Vec3 source = new Vec3(x, y, z);
        double radiusSq = radius * radius;
        if (!s.vanillaPlayers) {
            for (ServerPlayer player : level.players()) {
                if (player == except || !WANTED.contains(player.getUUID())) continue;
                if (player.distanceToSqr(x, y, z) >= radiusSq) continue;
                forWavefront(server, level, player, source, coupling, s.serverCalculationsBudget);
            }
            return false;
        }
        // Sent here, as the game would, but players without Wavefront get the worked-out sound.
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player == except || player.level().dimension() != dimension) continue;
            if (player.distanceToSqr(x, y, z) >= radiusSq) continue;
            if (WavefrontServer.hasIt(player.getUUID())) {
                player.connection.send(packet);
                if (forWavefront && WANTED.contains(player.getUUID())) forWavefront(server, level, player, source, coupling, s.serverCalculationsBudget);
            } else if (!VanillaSound.send(server, level, player, packet, x, y, z, coupling, s)) {
                player.connection.send(packet);
            }
        }
        return true;
    }

    /** Time for one working-out, taken from this tick's budget; {@link #end()} when done. */
    record Work(long start, long deadline) {
        void end() {
            spentInWindow += System.nanoTime() - start;
        }
    }

    /**
     * Starts working out a sound, or returns null if this tick's budget is spent or the land the
     * working-out could look at is not all loaded. With echoes, that land reaches as far as echoes are looked for.
     */
    static Work begin(ServerLevel level, Vec3 source, Vec3 listener, float budgetMs, boolean echoes) {
        long now = System.nanoTime();
        if (now - windowStart > 50_000_000L) {
            windowStart = now;
            spentInWindow = 0;
        }
        long budget = (long) (budgetMs * 1_000_000L);
        if (spentInWindow >= budget) {
            skippedBudget++;
            return null;
        }
        loadConfig();
        int margin = echoes ? Math.max(MARGIN, com.redsmods.wavefront.config.Config.getInstance().echoRange + 4) : MARGIN;
        if (!loadedAround(level, source, listener, margin)) {
            skippedUnloaded++;
            return null;
        }
        return new Work(now, now + Math.min(budget - spentInWindow, (long) (MOST_PER_SOUND_MS * 1_000_000L)));
    }

    private static void forWavefront(MinecraftServer server, ServerLevel level, ServerPlayer player, Vec3 source, double coupling, float budgetMs) {
        Vec3 listener = player.getEyePosition();
        Work work = begin(level, source, listener, budgetMs, false);
        if (work == null) return;
        AcousticSolver.Solved r;
        try {
            r = AcousticSolver.solve(level, player, listener, source, work.deadline(), coupling);
        } catch (Throwable t) {
            org.slf4j.LoggerFactory.getLogger("wavefront").debug("Wavefront: could not work out a sound", t);
            return;
        } finally {
            work.end();
        }
        if (r == null || r.partial) return; // cut short: the player's own answer is better
        solved++;
        StringBuilder out = outgoing.computeIfAbsent(player.getUUID(), id -> new StringBuilder());
        if (out.length() > 0) out.append(';');
        wavefront.mc.SolvedCode.write(out, source, listener, r);
        if (!flushQueued) {
            flushQueued = true;
            server.execute(() -> flush(server)); // after this tick: one message per player
        }
    }

    private static void flush(MinecraftServer server) {
        flushQueued = false;
        for (Map.Entry<UUID, StringBuilder> e : outgoing.entrySet()) {
            ServerPlayer player = server.getPlayerList().getPlayer(e.getKey());
            if (player != null && e.getValue().length() > 0) {
                player.sendSystemMessage(Component.translatableWithFallback(KEY, "", e.getValue().toString()), false);
            }
        }
        outgoing.clear();
    }

    /** Whether every chunk the working-out could look at is loaded, so nothing gets loaded or generated. */
    static boolean loadedAround(ServerLevel level, Vec3 a, Vec3 b, int margin) {
        Object chunks = level.getChunkSource(); // (always a ServerChunkCache; via Object so every Java version accepts the check)
        if (!(chunks instanceof ServerChunkCache cache)) return false;
        int x0 = ((int) Math.floor(Math.min(a.x, b.x)) - margin) >> 4, x1 = ((int) Math.floor(Math.max(a.x, b.x)) + margin) >> 4;
        int z0 = ((int) Math.floor(Math.min(a.z, b.z)) - margin) >> 4, z1 = ((int) Math.floor(Math.max(a.z, b.z)) + margin) >> 4;
        if ((long) (x1 - x0 + 1) * (z1 - z0 + 1) > 1600) return false; // a sound 600 blocks off: too much to check
        for (int cx = x0; cx <= x1; cx++) {
            for (int cz = z0; cz <= z1; cz++) {
                if (cache.getChunkNow(cx, cz) == null) return false;
            }
        }
        return true;
    }

    private static String soundName(Packet<?> packet) {
        try {
            net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound = packet instanceof ClientboundSoundPacket p ? p.getSound()
                    : ((ClientboundSoundEntityPacket) packet).getSound();
            return String.valueOf(BuiltInRegistries.SOUND_EVENT.getKey(sound.value()));
        } catch (Throwable t) {
            return null;
        }
    }

    /** On a dedicated server, the physics settings come from the server's own config/Wavefront.json5, if there is one. */
    static void loadConfig() {
        if (configLoaded) return;
        configLoaded = true;
        try {
            com.redsmods.wavefront.config.Config.CONFIG.load();
            com.redsmods.wavefront.config.Config.refreshEffective();
        } catch (Throwable t) {
            org.slf4j.LoggerFactory.getLogger("wavefront").warn("Wavefront: could not read the physics settings; using the usual ones", t);
        }
    }

    /** A player's Wavefront asks for (or stops asking for) the server's answers. */
    static void want(UUID player, boolean on) {
        if (on) WANTED.add(player);
        else WANTED.remove(player);
    }

    static void left(UUID player) {
        WANTED.remove(player);
    }

    /**
     * Works out one made-up sound near a spot and says how it went, for /wavefront testSound:
     * shows that working out sounds runs on this server and how long it takes.
     */
    static String test(ServerLevel level, Vec3 at) {
        Vec3 listener = at.add(0, 1.6, 0);
        Vec3 source = at.add(10, 1, 3);
        // Through the hook too, as a real sound would: a quiet click.
        level.playSound(null, source.x, source.y, source.z, net.minecraft.sounds.SoundEvents.STONE_BUTTON_CLICK_ON,
                net.minecraft.sounds.SoundSource.BLOCKS, 0.05f, 1f);
        // An operator asked, so loading the land round it is fine here (a real sound never does).
        for (int cx = ((int) Math.floor(listener.x) - MARGIN) >> 4; cx <= ((int) Math.floor(source.x) + MARGIN) >> 4; cx++) {
            for (int cz = ((int) Math.floor(Math.min(listener.z, source.z)) - MARGIN) >> 4; cz <= ((int) Math.floor(Math.max(listener.z, source.z)) + MARGIN) >> 4; cz++) {
                level.getChunk(cx, cz);
            }
        }
        if (!loadedAround(level, source, listener, MARGIN)) return "the land there could not be loaded";
        loadConfig();
        long start = System.nanoTime();
        // Whoever asked, or a stand-in, as the one listening (only used to say what they can see through).
        net.minecraft.world.entity.Entity ear = new net.minecraft.world.entity.item.ItemEntity(level, listener.x, listener.y, listener.z,
                net.minecraft.world.item.ItemStack.EMPTY);
        AcousticSolver.Solved r = AcousticSolver.solve(level, ear, listener, source, start + 50_000_000L, 0.0);
        double ms = (System.nanoTime() - start) / 1e6;
        int echoes = AcousticSolver.echoes(level, ear, listener, source, 0.4f).size();
        return String.format(java.util.Locale.ROOT, "worked out a sound 10 blocks away in %.1f ms: volume %.2f, bass %.2f, treble %.2f%s, %d echoes; sound hook %s",
                ms, r.gain, r.gainLF, r.gainHF, r.blocked ? ", blocked" : "", echoes, hookSeen ? "working" : "NOT SEEN");
    }
}
