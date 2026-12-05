package wavefront.mc;

import org.lwjgl.openal.AL10;
import org.lwjgl.openal.AL11;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.SOFTDeviceClock;
//? if >=1.20.5 {
import org.lwjgl.openal.SOFTSourceStartDelay;
//?}

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Starts sounds at a set moment instead of "as soon as possible".
 *
 * Sound travels 34 cm in one millisecond, so the speed-of-sound delay, and above all the
 * interference between two sources playing the same sound, need good timing. There are two
 * ways of getting it:
 *
 * Exact: OpenAL Soft can start a source at a given time on the audio device's own clock, exact
 * to one audio sample. This needs a recent audio library, which Minecraft has from 1.20.5 on.
 *
 * By timer: where that is missing (Minecraft 1.20 to 1.20.4, or an unusual audio set-up), this
 * class waits and starts the source itself. That is good to a few hundredths of a second:
 * plenty for an echo or for thunder arriving late, not enough for interference between two
 * sources.
 *
 * Every sound started in the same game tick is timed from the same reference instant, so the
 * gaps between them are kept even though each is handed to the audio thread a little later
 * than the last.
 */
public final class SoundClock {
    private SoundClock() {}

    /** How far ahead of "now" a tick's reference instant is set, so every sound can be scheduled in the future. */
    public static final long LEAD_NANOS = 30_000_000L;
    private static final long MAX_DELAY_NANOS = 2_000_000_000L;

    /** Whether this build of the mod can ask the audio library for an exact start at all. */
    private static final boolean CAN_ASK = /*? if >=1.20.5 {*/ true /*?} else {*/ /*false *//*?}*/;

    private static final Map<Integer, Long> startTimes = new ConcurrentHashMap<>();
    private static volatile int exact = -1; // -1 not checked yet, 0 by timer, 1 exact

    /** True once sounds can be given a start time, one way or the other. */
    public static boolean supported() {
        return mode() >= 0;
    }

    /** True if the audio device itself starts sounds at an exact time. */
    public static boolean exact() {
        return mode() == 1;
    }

    private static int mode() {
        int m = exact;
        if (m >= 0) return m;
        try {
            long context = ALC10.alcGetCurrentContext();
            if (context == 0) return -1; // audio not ready yet: ask again later
            long device = ALC10.alcGetContextsDevice(context);
            boolean ok = CAN_ASK && AL10.alIsExtensionPresent("AL_SOFT_source_start_delay")
                    && ALC10.alcIsExtensionPresent(device, "ALC_SOFT_device_clock");
            exact = ok ? 1 : 0;
        } catch (Throwable t) {
            exact = 0;
        }
        return exact;
    }

    /** For the start-up line in the log: how sounds are being timed on this machine. */
    public static String describe() {
        if (exact()) return "exact";
        boolean libraryHasIt = false;
        try {
            libraryHasIt = AL10.alIsExtensionPresent("AL_SOFT_source_start_delay");
        } catch (Throwable ignored) {
            // no audio at all
        }
        return "by timer (audio library offers exact starts: " + (libraryHasIt ? "yes" : "no") + ")";
    }

    /** The clock that start times are measured on, in nanoseconds, or 0 if there is none yet. */
    public static long now() {
        int m = mode();
        if (m < 0) return 0;
        if (m == 0) return System.nanoTime();
        try {
            long device = ALC10.alcGetContextsDevice(ALC10.alcGetCurrentContext());
            return SOFTDeviceClock.alcGetInteger64vSOFT(device, SOFTDeviceClock.ALC_DEVICE_CLOCK_SOFT);
        } catch (Throwable t) {
            // Sounds already given a time on the device's clock would be wrong on the timer's.
            startTimes.clear();
            exact = 0;
            return System.nanoTime();
        }
    }

    /** Remembers when an OpenAL source should start. Picked up when Minecraft plays that source. */
    public static void schedule(int source, long startNanos) {
        startTimes.put(source, startNanos);
    }

    /** The start time for a sound in the batch timed from {@code reference}, delayed by {@code seconds}. */
    public static long startTime(long reference, double seconds) {
        long delay = (long) (Math.max(0, seconds) * 1_000_000_000.0);
        return reference + Math.min(delay, MAX_DELAY_NANOS);
    }

    /** A source that should join in partway through, a set time behind one that is already playing. */
    private record Follow(int leader, double lagSeconds) {}

    private static final Map<Integer, Follow> follows = new ConcurrentHashMap<>();

    /**
     * Remembers that a source should start partway through its sound, {@code lagSeconds} behind
     * where {@code leader} is at that moment. Used for an echo that begins while its sound is
     * already playing.
     */
    public static void follow(int source, int leader, double lagSeconds) {
        follows.put(source, new Follow(leader, lagSeconds));
    }

    /** Moves a source's starting point to match its leader. Only works for sounds held whole in memory. */
    private static void joinIn(int source, Follow follow) {
        try {
            if (!AL10.alIsSource(follow.leader)) return;
            int buffer = AL10.alGetSourcei(source, AL10.AL_BUFFER);
            if (buffer == 0) return;
            int bytes = AL10.alGetBufferi(buffer, AL10.AL_SIZE), channels = AL10.alGetBufferi(buffer, AL10.AL_CHANNELS);
            int bits = AL10.alGetBufferi(buffer, AL10.AL_BITS), rate = AL10.alGetBufferi(buffer, AL10.AL_FREQUENCY);
            if (bytes <= 0 || channels <= 0 || bits < 8 || rate <= 0) return;
            double length = bytes / (channels * (bits / 8.0)) / rate;
            // The lag is in real seconds; a sound played faster or slower covers more or less of itself in that time.
            double at = AL10.alGetSourcef(follow.leader, AL11.AL_SEC_OFFSET)
                    - follow.lagSeconds * AL10.alGetSourcef(follow.leader, AL10.AL_PITCH);
            if (AL10.alGetSourcei(source, AL10.AL_LOOPING) == AL10.AL_TRUE) {
                at -= Math.floor(at / length) * length; // wrap round the loop
            }
            at = Math.max(0.0, Math.min(length - 0.01, at));
            AL10.alSourcef(source, AL11.AL_SEC_OFFSET, (float) at);
            AL10.alGetError(); // a refused offset just means the copy starts from the beginning
        } catch (Throwable ignored) {
            // the copy still plays, from the beginning
        }
    }

    /** Called in place of alSourcePlay: starts the source at its scheduled time if it has one. */
    public static void play(int source) {
        waiting.remove(source); // a source number is handed out again once its sound is over
        Follow follow = follows.remove(source);
        if (follow != null) {
            startTimes.remove(source);
            joinIn(source, follow);
            AL10.alSourcePlay(source);
            return;
        }
        Long start = startTimes.remove(source);
        if (start != null && exact == 1) {
            //? if >=1.20.5 {
            try {
                SOFTSourceStartDelay.alSourcePlayAtTimeSOFT(source, start);
                return;
            } catch (Throwable t) {
                // Time sounds by timer from now on. This one, and any others already given a
                // time on the device's clock, start straight away.
                exact = 0;
                startTimes.clear();
                start = null;
            }
            //?}
        }
        if (start != null) {
            long wait = start - System.nanoTime();
            // (A wait longer than any delay the mod asks for means the time was not meant for this clock.)
            if (wait > SOONEST_NANOS && wait <= MAX_DELAY_NANOS + 4 * LEAD_NANOS + SoundRhythm.MOST_NANOS) {
                later(source, start);
                return;
            }
        }
        AL10.alSourcePlay(source);
    }

    // ------------------------------------------------------------------ by timer

    /** A wait shorter than this is not worth a timer: the sound just starts. */
    private static final long SOONEST_NANOS = 2_000_000L;
    /** While the game is paused, a waiting sound looks again this often. */
    private static final long PAUSED_NANOS = 50_000_000L;

    private static final Map<Integer, Long> waiting = new ConcurrentHashMap<>();
    private static ScheduledExecutorService timer;

    private static synchronized ScheduledExecutorService timer() {
        if (timer == null) {
            timer = Executors.newSingleThreadScheduledExecutor(task -> {
                Thread thread = new Thread(task, "Wavefront sound timer");
                thread.setDaemon(true);
                return thread;
            });
        }
        return timer;
    }

    /** Starts this source when the timer's clock reaches {@code start}. */
    private static void later(int source, long start) {
        waiting.put(source, start);
        try {
            timer().schedule(() -> due(source, start), Math.max(0L, start - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (Throwable t) {
            waiting.remove(source);
            AL10.alSourcePlay(source);
        }
    }

    private static void due(int source, long start) {
        try {
            // Not if the sound was stopped, started some other way, or the source handed to another sound meanwhile.
            if (!waiting.remove(source, start)) return;
            if (net.minecraft.client.Minecraft.getInstance().isPaused()) {
                later(source, System.nanoTime() + PAUSED_NANOS);
                return;
            }
            if (!AL10.alIsSource(source) || AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE) != AL10.AL_INITIAL) return;
            AL10.alSourcePlay(source);
        } catch (Throwable ignored) {
            // the sound engine was shut down meanwhile
        }
    }

    /** Forgets everything; called when the sound engine restarts. */
    public static void reset() {
        startTimes.clear();
        follows.clear();
        waiting.clear();
        exact = -1;
    }
}
