package wavefront.mc;

import com.redsmods.wavefront.wrappers.RedPermeatedSoundInstance;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Housekeeping for the blast wave's extra bass copies (see {@link wavefront.acoustics.BlastWave}):
 * how many may play at once, and keeping reverb off them. A copy is only there for its bass; if
 * the whole of it went into the reverb as well, a bang would be heard several times over.
 */
public final class Blast {
    private Blast() {}

    /** At most this many copies at once: two bangs' worth. A chain of TNT gets them for the first bangs only. */
    private static final int MOST_AT_ONCE = 8;
    /** A copy is counted as playing for this long: the latest start (half a second) plus the length of an explosion sound. */
    private static final long HOLD_NANOS = 3_000_000_000L;

    private static final long[] FREE_AT = new long[MOST_AT_ONCE];
    private static final Map<Integer, RedPermeatedSoundInstance> NO_REVERB = new ConcurrentHashMap<>();

    /** Asks for room for this many copies. All or nothing, so a bang never gets half its tail. */
    public static synchronized boolean claim(int copies) {
        long now = System.nanoTime();
        int free = 0;
        for (long until : FREE_AT) if (until - now <= 0) free++;
        if (copies <= 0 || free < copies) return false;
        for (int i = 0; i < FREE_AT.length && copies > 0; i++) {
            if (FREE_AT[i] - now <= 0) {
                FREE_AT[i] = now + HOLD_NANOS;
                copies--;
            }
        }
        return true;
    }

    /** Called when a copy has been given its audio source. */
    public static void started(int source, RedPermeatedSoundInstance copy) {
        NO_REVERB.put(source, copy);
    }

    /** True if this audio source belongs to a copy, which must not be given reverb. */
    public static boolean dry(int source) {
        return !NO_REVERB.isEmpty() && NO_REVERB.containsKey(source);
    }

    /** Drops the copies that have finished. The game hands their audio sources on to other sounds, which do want reverb. */
    public static void tidy(Predicate<RedPermeatedSoundInstance> stillPlaying) {
        if (NO_REVERB.isEmpty()) return;
        NO_REVERB.values().removeIf(copy -> !stillPlaying.test(copy));
    }

    /** Forgets everything, for leaving a world. */
    public static synchronized void clear() {
        NO_REVERB.clear();
        java.util.Arrays.fill(FREE_AT, 0L);
    }
}
