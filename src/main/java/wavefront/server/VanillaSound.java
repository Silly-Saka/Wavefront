package wavefront.server;

import net.minecraft.core.Holder;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import wavefront.mc.AcousticSolver;

import java.util.ArrayList;
import java.util.List;

/**
 * Wavefront's sound for players without it ({@code vanillaPlayers}), in the way Sound Physics
 * Perfected's ray tracing changes a sound: where it seems to come from and how loud it is, plus
 * when it arrives and its echoes. The server works out the sound as it would for a player with
 * Wavefront, then sends the player's game an ordinary sound instead of the original:
 * <ul>
 *   <li>from the direction it really arrives from (round the corner, through the doorway), placed
 *       2 blocks away in that direction with the volume that makes it as loud as Wavefront would
 *       (the game's own fall-off is linear, so this can be worked out exactly);</li>
 *   <li>late by the time sound takes to get there (343 blocks a second);</li>
 *   <li>with up to four echoes off the walls, floor and ceiling, each sent as its own quieter,
 *       later copy from the direction of the wall.</li>
 * </ul>
 * What an ordinary game cannot do is muffle: a sound behind a wall is quieter but not duller.
 */
final class VanillaSound {
    private VanillaSound() {}

    /** How far from the listener the sound is placed, in blocks: near enough that the game's fall-off barely matters. */
    private static final double PLACE = 2.0;
    /** Quieter than this (about -46 dB) is not sent at all. */
    private static final float SILENT = 0.005f;
    private static final int MOST_ECHOES = 4;
    private static final java.util.Timer LATER = new java.util.Timer("Wavefront late sounds", true);

    /**
     * Sends the player the worked-out sound. Returns false if it could not be worked out (out of
     * time this tick, or the land round it is not loaded), for the original to be sent instead.
     */
    static boolean send(MinecraftServer server, ServerLevel level, ServerPlayer player, Packet<?> packet,
                        double x, double y, double z, double coupling, ServerSettings s) {
        Holder<SoundEvent> sound;
        SoundSource category;
        float volume, pitch;
        long seed;
        if (packet instanceof ClientboundSoundPacket p) {
            sound = p.getSound(); category = p.getSource(); volume = p.getVolume(); pitch = p.getPitch(); seed = p.getSeed();
        } else if (packet instanceof ClientboundSoundEntityPacket p) {
            sound = p.getSound(); category = p.getSource(); volume = p.getVolume(); pitch = p.getPitch(); seed = p.getSeed();
        } else {
            return false;
        }
        Vec3 source = new Vec3(x, y, z);
        Vec3 listener = player.getEyePosition();
        ServerCalculations.Work work = ServerCalculations.begin(level, source, listener, s.serverCalculationsBudget, true);
        if (work == null) return false;
        AcousticSolver.Solved r;
        List<AcousticSolver.EchoResult> echoes;
        try {
            r = AcousticSolver.solve(level, player, listener, source, work.deadline(), coupling);
            if (r == null || r.partial) return false;
            float unblocked = Math.max(0f, 1f - (float) listener.distanceTo(source) / (16f * Math.max(volume, 1f)));
            echoes = new ArrayList<>(AcousticSolver.echoes(level, player, listener, source, unblocked));
        } catch (Throwable t) {
            return false;
        } finally {
            work.end();
        }
        ServerCalculations.vanillaSolved++;

        // The main sound: as loud as Wavefront would play it, from where it seems to come from.
        float range = 16f * Math.max(volume, 1f);
        float target = Math.min(volume, 1f) * r.gain * Math.max(0f, 1f - r.pathLength / range);
        if (target >= SILENT) later(server, player, packetAt(sound, category, toward(listener, r.position), target, pitch, seed), r.seconds);

        // The echoes, loudest first.
        echoes.sort((a, b) -> Float.compare(b.gain, a.gain));
        int sent = 0;
        for (AcousticSolver.EchoResult echo : echoes) {
            if (sent >= MOST_ECHOES) break;
            float loud = Math.min(volume, 1f) * echo.gain;
            if (loud < SILENT * 2) break;
            later(server, player, packetAt(sound, category, toward(listener, echo.position), loud, pitch, seed), echo.seconds);
            sent++;
        }
        return true;
    }

    /** A spot {@link #PLACE} blocks from the listener towards where the sound seems to come from. */
    private static Vec3 toward(Vec3 listener, Vec3 from) {
        Vec3 d = from.subtract(listener);
        double len = d.length();
        if (len < 1e-3) return listener;
        return listener.add(d.scale(PLACE / len));
    }

    /**
     * The sound at a spot, with the volume that makes it this loud at the listener. The game plays
     * a sound at min(volume, 1) times (1 - distance / (16 x max(volume, 1))), so at 2 blocks a
     * volume up to 1 gives up to 7/8, and anything louder needs a volume above 1.
     */
    private static ClientboundSoundPacket packetAt(Holder<SoundEvent> sound, SoundSource category, Vec3 at, float loudness, float pitch, long seed) {
        return new ClientboundSoundPacket(sound, category, at.x, at.y, at.z, volumeFor(loudness), pitch, seed);
    }

    /** Sends it now, or after the time the sound takes to arrive. */
    private static void later(MinecraftServer server, ServerPlayer player, ClientboundSoundPacket packet, float seconds) {
        long ms = Math.round(seconds * 1000);
        if (ms < 25) {
            player.connection.send(packet);
            return;
        }
        LATER.schedule(new java.util.TimerTask() {
            @Override
            public void run() {
                try {
                    server.execute(() -> {
                        if (!player.hasDisconnected()) player.connection.send(packet);
                    });
                } catch (Throwable stopping) {
                    // the server is shutting down
                }
            }
        }, ms);
    }

    static float volumeFor(float loudness) {
        float near = (float) (1 - PLACE / 16);
        return loudness <= near ? loudness / near : (float) (PLACE / (16 * Math.max(1e-3, 1 - Math.min(loudness, 0.995f))));
    }
}
