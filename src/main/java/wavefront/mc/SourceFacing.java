package wavefront.mc;

import com.redsmods.wavefront.config.Config;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import wavefront.acoustics.Directivity;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Which way whoever made a sound was facing, so that a voice is quieter and duller from behind
 * (see {@link Directivity}). Only voices: a mob's calls, a player's cries, a villager's mutter.
 * Footsteps, hits and the like come from the body, not the mouth, and are left as they are.
 *
 * The speaker is found when the game makes the sound, on the game's own thread: the entity
 * standing where the sound was made.
 */
public final class SourceFacing {
    private SourceFacing() {}

    /** Parts of a sound's name that mark it as a voice, in the game's naming and most mods'. */
    private static final Set<String> VOICE = Set.of("ambient", "hurt", "death", "say", "yes", "no", "trade",
            "celebrate", "angry", "growl", "roar", "bark", "howl", "whine", "pant", "hiss", "purr", "meow",
            "scream", "idle", "call", "cry", "laugh", "sing", "grunt", "moan", "snore", "squeal", "groan", "chirp");

    private static final Map<SoundInstance, Vec3> FACING = Collections.synchronizedMap(new WeakHashMap<>());

    /** Called when the game makes a sound: notes which way its speaker faces, if it is a voice. */
    public static void noteSpeaker(Level level, SoundInstance sound, Vec3 at) {
        try {
            if (!Config.getInstance().sourceFacing) return;
            SoundSource kind = sound.getSource();
            if (kind != SoundSource.PLAYERS && kind != SoundSource.HOSTILE && kind != SoundSource.NEUTRAL && kind != SoundSource.VOICE) return;
            if (!isVoice(Platform.soundName(sound))) return;
            AABB near = new AABB(at.x - 0.3, at.y - 0.3, at.z - 0.3, at.x + 0.3, at.y + 0.3, at.z + 0.3);
            Entity speaker = null;
            double nearest = Double.MAX_VALUE;
            for (Entity e : level.getEntities((Entity) null, near)) {
                double dx = e.getX() - at.x, dy = e.getY() - at.y, dz = e.getZ() - at.z;
                double d = dx * dx + dy * dy + dz * dz;
                if (d < nearest) {
                    nearest = d;
                    speaker = e;
                }
            }
            if (speaker == null || speaker == Minecraft.getInstance().player) return; // one's own voice is heard from inside
            FACING.put(sound, facing(speaker));
        } catch (Throwable ignored) {
            // the sound is heard the same from every side
        }
    }

    /** Which way an entity's face points. */
    public static Vec3 facing(Entity e) {
        return Vec3.directionFromRotation(e.getXRot(), e.getYHeadRot());
    }

    /** Whether a sound's name marks it as a voice. */
    static boolean isVoice(String name) {
        int colon = name.indexOf(':');
        for (String part : name.substring(colon + 1).split("[._/]")) {
            if (VOICE.contains(part)) return true;
        }
        return false;
    }

    /**
     * For a sound noted by {@link #noteSpeaker}: {volume, bass, treble} factors for a listener at
     * {@code listener}, or null for a sound that is the same from every side.
     */
    public static double[] factors(SoundInstance original, Vec3 source, Vec3 listener) {
        if (original == null || !Config.getInstance().sourceFacing) return null;
        Vec3 facing = FACING.get(original);
        return facing == null ? null : factors(facing, source, listener);
    }

    /** As above, for a speaker facing {@code facing}. */
    public static double[] factors(Vec3 facing, Vec3 source, Vec3 listener) {
        Vec3 toListener = listener.subtract(source);
        double length = toListener.length();
        if (length < 0.5) return null; // right beside the mouth
        return Directivity.factors(facing.dot(toListener) / length);
    }
}
