package wavefront.mc;

import net.minecraft.client.resources.sounds.SoundInstance;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Keeps sounds in the rhythm the game made them in.
 *
 * Every sound is worked out in the background before it is played, in rounds: the sounds that
 * came in while one round was running wait for the next. Played as each round finished, they
 * all started together. For a sound made now and then that did not matter, but rain is many
 * short sounds a second, and it came out in bursts, one per round, each dying away before the
 * next: heard as rain that keeps starting and stopping. It was worse while moving, because
 * then every playing sound has to be worked out again and rounds take longer.
 *
 * So each sound is now timed from when the game made it: it starts a fixed time later (plus its
 * own travel time), the same for every sound, so the gaps between sounds are kept as the game
 * made them. That fixed time follows how long sounds have recently had to wait to be worked out.
 * A sound that took longer than that is played as soon as it can be.
 */
public final class SoundRhythm {
    private SoundRhythm() {}

    /** Switched off only by the listening test, to compare with the old way. */
    public static volatile boolean enabled = true;

    /** The hold never goes over this: past it, sounds would lag noticeably behind what is seen. */
    public static final long MOST_NANOS = 150_000_000L;
    /** The hold covers this share of recent waits; the rest start as soon as they can. */
    private static final double SHARE = 0.9;
    /** How far back the waits are looked at. */
    private static final long WINDOW_NANOS = 3_000_000_000L;

    /** When the game made each sound still waiting to be played, on the sound clock. */
    private static final Map<SoundInstance, Long> made = Collections.synchronizedMap(new WeakHashMap<>());
    /** Recent waits: when the sound was ready, and how long it had waited. Game thread only. */
    private static final ArrayDeque<long[]> waits = new ArrayDeque<>();
    private static long hold = SoundClock.LEAD_NANOS, lastHoldAt = 0L;

    // Every sound made in the same game tick shares one reading of the clock, so two identical
    // sounds made together stay exactly together.
    private static int tick, clockTick = -1;
    private static long tickClock;

    /** Called once per game tick, before the sounds of the tick come in. */
    public static void newTick() {
        tick++;
    }

    /** How many sounds the mod has taken in to work on, for the listening test. */
    public static final java.util.concurrent.atomic.AtomicLong taken = new java.util.concurrent.atomic.AtomicLong();

    /** Called when the game asks for a sound: notes when, on the sound clock. */
    public static void made(SoundInstance sound) {
        taken.incrementAndGet();
        if (sound == null || !SoundClock.supported()) return;
        if (clockTick != tick) {
            tickClock = SoundClock.now();
            clockTick = tick;
        }
        if (tickClock != 0L) made.put(sound, tickClock);
    }

    /** When the game made this sound, on the sound clock, or 0 if not known. */
    public static long madeAt(SoundInstance original) {
        if (original == null || !enabled) return 0L;
        Long at = made.get(original);
        return at == null ? 0L : at;
    }

    /**
     * Called as a batch of worked-out sounds is about to be played, once for each that knows
     * when it was made: notes how long it had to wait.
     */
    public static void waited(long madeAt, long now) {
        if (madeAt == 0L || now <= madeAt) return;
        waits.addLast(new long[]{now, now - madeAt});
    }

    /**
     * How long after it was made every sound is now started (before its own travel time).
     *
     * It follows how long most sounds have recently had to wait, but never quickly: at most a
     * tenth as fast as time goes by. A sudden jump would leave a gap in every sound at once (a
     * longer hold means everything from then on starts later), and that was heard as stutter
     * whenever turning or moving made the game busier for a moment. Followed slowly, the sounds
     * just come a little closer together or further apart than they were made, by at most a
     * tenth, which cannot be heard. A sound that waited longer than the hold starts as soon as it
     * can.
     */
    public static long hold(long now) {
        while (!waits.isEmpty() && now - waits.peekFirst()[0] > WINDOW_NANOS) waits.removeFirst();
        long wanted = SoundClock.LEAD_NANOS;
        if (!waits.isEmpty()) {
            long[] all = new long[waits.size()];
            int i = 0;
            for (long[] w : waits) all[i++] = w[1];
            Arrays.sort(all);
            long typical = all[Math.min(all.length - 1, (int) Math.floor(all.length * SHARE))];
            wanted = Math.min(MOST_NANOS, typical + SoundClock.LEAD_NANOS);
        }
        long elapsed = lastHoldAt == 0L ? 0L : Math.max(0L, Math.min(now - lastHoldAt, 1_000_000_000L));
        lastHoldAt = now;
        long step = elapsed / 10;
        if (wanted > hold) hold = Math.min(wanted, hold + step);
        else hold = Math.max(wanted, hold - step);
        return hold;
    }

    /** How long sounds are being held, in milliseconds, for Show Timings. */
    public static double holdMillis() {
        return hold / 1e6;
    }

    /** Forgets everything, when the sound engine starts over. */
    public static void reset() {
        made.clear();
        waits.clear();
        hold = SoundClock.LEAD_NANOS;
        lastHoldAt = 0L;
    }
}
