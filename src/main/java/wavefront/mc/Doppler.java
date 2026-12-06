package wavefront.mc;

import com.redsmods.wavefront.config.Config;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.openal.AL10;

/**
 * Doppler shift: pitch rises as you and a sound approach each other and falls as you part.
 * OpenAL does the shifting itself once it is told how fast the listener and each source move;
 * Minecraft never tells it, so this class does.
 */
public final class Doppler {
    private Doppler() {}

    private static final double TICKS_PER_SECOND = 20.0;
    /** A jump faster than this in one tick is a teleport or respawn, not movement. */
    private static final double MAX_SPEED = 120.0;

    private static Vec3 lastListener;
    private static double vx, vy, vz;
    // Copies for the voice chat thread, which works out its own shift.
    private static volatile double[] listenerVelocity = {0, 0, 0};
    private static volatile double speedOfSoundNow = 343.0;

    /** The listener's speed in blocks per second, as last measured. Safe to read from any thread. */
    public static double[] listenerVelocity() {
        return listenerVelocity;
    }

    /** The speed of sound where the listener's head is: about 343 in air (it follows the air's temperature), about 1447 under water. */
    public static double speedOfSound() {
        return speedOfSoundNow;
    }

    /** Call once per game tick with the listener's position. */
    public static void tick(Vec3 listener, boolean paused, double speedOfSound) {
        Config cfg = Config.getInstance();
        lastAt = null; // (kept only within a tick, so nothing from a world left behind is held on to)
        lastMaker = null;
        try {
            // Under water sound is about four times faster, so the same movement shifts pitch four times less.
            org.lwjgl.openal.AL11.alSpeedOfSound((float) Math.max(1.0, speedOfSound));
            AL10.alDopplerFactor(cfg.doppler ? Math.max(0f, cfg.dopplerStrength) : 0f);
            if (paused || lastListener == null) {
                vx = vy = vz = 0;
            } else {
                double nx = (listener.x - lastListener.x) * TICKS_PER_SECOND;
                double ny = (listener.y - lastListener.y) * TICKS_PER_SECOND;
                double nz = (listener.z - lastListener.z) * TICKS_PER_SECOND;
                if (nx * nx + ny * ny + nz * nz > MAX_SPEED * MAX_SPEED) {
                    nx = ny = nz = 0;
                }
                // Blend with the last value so one uneven tick does not make the pitch wobble.
                vx = vx * 0.5 + nx * 0.5;
                vy = vy * 0.5 + ny * 0.5;
                vz = vz * 0.5 + nz * 0.5;
            }
            lastListener = listener;
            listenerVelocity = new double[]{vx, vy, vz};
            speedOfSoundNow = Math.max(1.0, speedOfSound);
            AL10.alListener3f(AL10.AL_VELOCITY, (float) vx, (float) vy, (float) vz);
        } catch (Throwable ignored) {
            // audio not ready: try again next tick
        }
    }

    /** Tells OpenAL how fast one sound source is moving, in blocks per second. */
    public static void setSourceVelocity(int source, double x, double y, double z) {
        try {
            if (x * x + y * y + z * z > MAX_SPEED * MAX_SPEED) {
                x = y = z = 0;
            }
            AL10.alSource3f(source, AL10.AL_VELOCITY, (float) x, (float) y, (float) z);
        } catch (Throwable ignored) {
            // a failed update must never interrupt audio
        }
    }

    // ------------------------------------------------------------------ short sounds from things that move

    /** How fast the thing that made a sound was moving, kept from when the sound is first seen until it is played. */
    private static final java.util.Map<net.minecraft.client.resources.sounds.SoundInstance, Vec3> MAKERS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * A short sound such as a footstep does not move while it plays, but whoever made it may be
     * running. This looks for the player or creature standing where the sound is and notes its
     * speed, so the sound gets the right Doppler shift. Sounds that follow their source while
     * they play (minecarts, elytra) report their own movement and are left alone, as are block,
     * weather and music sounds. Call on the game thread.
     */
    public static void noteMaker(net.minecraft.world.level.Level level, net.minecraft.client.resources.sounds.SoundInstance sound, Vec3 at) {
        try {
            if (!Config.getInstance().doppler || sound instanceof net.minecraft.client.resources.sounds.TickableSoundInstance) return;
            net.minecraft.sounds.SoundSource kind = sound.getSource();
            if (kind != net.minecraft.sounds.SoundSource.PLAYERS && kind != net.minecraft.sounds.SoundSource.HOSTILE
                    && kind != net.minecraft.sounds.SoundSource.NEUTRAL) return;
            net.minecraft.world.entity.Entity maker = makerAt(level, at);
            if (maker == null) return;
            // Where it was a tick ago against where it is now. (The game's own speed figure is not kept up to date for other players.)
            Vec3 speed = new Vec3(maker.getX() - maker.xo, maker.getY() - maker.yo, maker.getZ() - maker.zo).scale(TICKS_PER_SECOND);
            double fast = speed.lengthSqr();
            if (fast < 0.25 || fast > MAX_SPEED * MAX_SPEED) return; // standing about, or a teleport
            MAKERS.put(sound, speed);
        } catch (Throwable ignored) {
            // without it the sound simply gets no shift from its maker's movement
        }
    }

    private static Vec3 lastAt;
    private static net.minecraft.world.entity.Entity lastMaker;

    /**
     * Whoever made a sound: the entity nearest the spot it was made at, within a third of a block,
     * or null. The answer for the last spot is kept, since a new sound is asked about twice in a
     * row (here, and for which way its maker faces in SourceFacing). Game thread only.
     */
    static net.minecraft.world.entity.Entity makerAt(net.minecraft.world.level.Level level, Vec3 at) {
        if (at == lastAt) return lastMaker;
        net.minecraft.world.phys.AABB near = new net.minecraft.world.phys.AABB(at.x - 0.3, at.y - 0.3, at.z - 0.3, at.x + 0.3, at.y + 0.3, at.z + 0.3);
        net.minecraft.world.entity.Entity maker = null;
        double nearest = Double.MAX_VALUE;
        for (net.minecraft.world.entity.Entity e : level.getEntities((net.minecraft.world.entity.Entity) null, near)) {
            double dx = e.getX() - at.x, dy = e.getY() - at.y, dz = e.getZ() - at.z;
            double d = dx * dx + dy * dy + dz * dz;
            if (d < nearest) {
                nearest = d;
                maker = e;
            }
        }
        lastAt = at;
        lastMaker = maker;
        return maker;
    }

    /** The speed noted by {@link #noteMaker} for this sound, in blocks per second, or zero. */
    public static Vec3 makerVelocity(net.minecraft.client.resources.sounds.SoundInstance sound) {
        Vec3 speed = MAKERS.remove(sound);
        return speed == null ? Vec3.ZERO : speed;
    }

    public static void reset() {
        lastListener = null;
        vx = vy = vz = 0;
    }
}
