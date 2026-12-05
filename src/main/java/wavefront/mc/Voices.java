package wavefront.mc;

import com.redsmods.wavefront.wrappers.RedPermeatedSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Keeps the number of sounds playing at once within what the audio library can mix in time.
 *
 * Every sound playing at once is mixed on its own, and with Directional Audio (the headphone
 * mode) each one is also shaped separately for each ear, which costs several times as much. On a
 * player's computer with Directional Audio on, the audio kept up with 67 and 94 sounds playing
 * and fell to 65% and 56% of real time with 128 and 134: heard as the audio lagging and
 * stuttering while the game itself ran smoothly. With it off, the same scenes were fine.
 *
 * On top of the game's own sounds the mod plays extra ones: an echo copy for each wall, floor or
 * ceiling a sound bounces off, and the blast wave's bass copies. Those extras are what is left out
 * once too many sounds are playing, or as soon as the audio is measured falling behind; the
 * sounds the game asked for always play. When extras are left out, the quietest go first.
 */
public final class Voices {
    private Voices() {}

    public static final byte GAME = 0, MAIN = 1, ECHO = 2, BLAST = 3;

    /** With Directional Audio on, extras are only added while fewer than this many sounds play. */
    public static final int MOST_HEADPHONES = 72;
    /** Otherwise. (Minecraft itself has room for about 250 at once.) */
    public static final int MOST = 160;
    /** Below this share of real time, the audio is falling behind. */
    private static final double BEHIND = 0.93;
    /** How long extras are left out after the audio was seen falling behind. */
    private static final long REST_NANOS = 3_000_000_000L;

    /** Switched off only by the listening test, to compare with no limit. */
    public static volatile boolean enabled = true;

    private static final byte[] KIND = new byte[4096];
    /** Sounds playing at the last count (once a tick), in all and by kind. */
    public static volatile int playing, echoes, blasts;
    /** Extras queued since the last two counts: not yet playing, but about to be. */
    private static final AtomicInteger queuedNow = new AtomicInteger(), queuedBefore = new AtomicInteger();
    /** One-off sounds left out because nothing of them would be heard. */
    public static final AtomicInteger silent = new AtomicInteger();
    /** Extras left out since the last report. */
    public static final AtomicInteger leftOut = new AtomicInteger();
    private static volatile long restUntil;
    private static volatile int headphones = -1;

    /** What each channel is playing, for the listening test. */
    private static final String[] NAME = new String[KIND.length];

    /** Notes what kind of sound a channel was just given to. */
    public static void handedOut(int source, SoundInstance key) {
        if (source <= 0 || source >= KIND.length) return;
        byte kind = GAME;
        if (key instanceof RedPermeatedSoundInstance p) kind = p.isBlastCopy() ? BLAST : p.isFixedEcho() ? ECHO : MAIN;
        KIND[source] = kind;
        if (keepNames || forTimings) {
            try {
                NAME[source] = Platform.soundName(key) + (kind == ECHO ? " (echo)" : kind == BLAST ? " (blast)" : kind == MAIN ? "" : " (vanilla)");
            } catch (Throwable t) {
                NAME[source] = "?";
            }
        }
    }

    /** Set by the listening test: note what is playing, by name. */
    public static volatile boolean keepNames = false;
    /** Set while Show Timings is on, which names the sounds most of the playing ones are. */
    public static volatile boolean forTimings = false;

    /** The few sounds most of those playing are, shortest names, such as "rain 40, skeleton.ambient echo 12". */
    public static String most(int how) {
        // Short names, counted together: "minecraft:entity.skeleton.ambient" and
        // "minecraft:entity.skeleton.step" are both "skeleton"; "weather.rain.above" is "rain".
        java.util.Map<String, Integer> shortened = new java.util.HashMap<>();
        for (java.util.Map.Entry<String, Integer> e : names.entrySet()) {
            String name = e.getKey();
            boolean echo = name.endsWith(" (echo)");
            name = name.replaceAll(" \\(.*\\)$", "");
            int colon = name.indexOf(':');
            if (colon >= 0) name = name.substring(colon + 1);
            for (String common : new String[]{"entity.", "block.", "weather.", "ambient.", "item."}) {
                if (name.startsWith(common)) name = name.substring(common.length());
            }
            int dot = name.indexOf('.');
            if (dot > 0) name = name.substring(0, dot);
            if (echo) name += " echo";
            shortened.merge(name, e.getValue(), Integer::sum);
        }
        java.util.List<java.util.Map.Entry<String, Integer>> all = new java.util.ArrayList<>(shortened.entrySet());
        all.sort((a, b) -> b.getValue() - a.getValue());
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < Math.min(how, all.size()); i++) {
            if (out.length() > 0) out.append(", ");
            out.append(all.get(i).getKey()).append(' ').append(all.get(i).getValue());
        }
        return out.toString();
    }
    private static int countAll, countEchoes, countBlasts, countMains;
    private static final java.util.Map<String, Integer> counting = new java.util.HashMap<>();
    /** What was playing at the last count, by name, with how many of each (listening test only). */
    public static volatile java.util.Map<String, Integer> names = java.util.Map.of();
    /** Sounds the mod itself plays (not copies) at the last count. */
    public static volatile int mains;

    /** A count of playing sounds begins (once a tick, on the thread that plays sounds). */
    public static void countBegins() {
        countAll = countEchoes = countBlasts = countMains = 0;
        counting.clear();
    }

    /** One playing sound, by its audio source. */
    public static void playingNow(int source) {
        countAll++;
        byte kind = kind(source);
        if (kind == ECHO) countEchoes++;
        else if (kind == BLAST) countBlasts++;
        else if (kind == MAIN) countMains++;
        if ((keepNames || forTimings) && source > 0 && source < NAME.length) counting.merge(NAME[source] == null ? "?" : NAME[source], 1, Integer::sum);
    }

    public static void countEnds() {
        mains = countMains;
        if (keepNames || forTimings) names = new java.util.HashMap<>(counting);
        counted(countAll, countEchoes, countBlasts);
    }

    public static byte kind(int source) {
        return source > 0 && source < KIND.length ? KIND[source] : GAME;
    }

    /** The count of playing sounds, made once a tick. */
    private static void counted(int all, int echoCopies, int blastCopies) {
        if (headphones < 0) headphones = SourceSize.headphoneMode() ? 1 : 0; // asked on the sound thread
        playing = all;
        echoes = echoCopies;
        blasts = blastCopies;
        queuedBefore.set(queuedNow.getAndSet(0));
    }

    private static double lastShare = 1.0;

    /**
     * How well the audio kept up over the last quarter second, as a share of real time. The audio
     * clock moves in steps, so one reading a little low can be chance; two in a row, or one far
     * low, is the audio falling behind.
     */
    public static void audioKeptUp(double share) {
        if (share <= 0) return;
        if (share < BEHIND && (lastShare < BEHIND || share < BEHIND - 0.08)) restUntil = System.nanoTime() + REST_NANOS;
        lastShare = share;
    }

    /** Whether extras are being left out because the audio fell behind a moment ago. */
    public static boolean resting() {
        return enabled && System.nanoTime() < restUntil;
    }

    /** Whether Directional Audio is on, as last seen on the thread that plays sounds. */
    public static boolean headphones() {
        return headphones == 1;
    }

    public static int most() {
        return headphones == 1 ? MOST_HEADPHONES : MOST;
    }

    /**
     * How many of the extra sounds wanted can be played now (0 up to wanted), and counts those
     * as about to play. The caller keeps the loudest that many and leaves out the rest.
     */
    public static int room(int wanted) {
        return room(wanted, false);
    }

    /** As {@link #room(int)}, but all or nothing: true if every one of them can play. */
    public static boolean roomForAll(int wanted) {
        return wanted <= 0 || room(wanted, true) == wanted;
    }

    private static int room(int wanted, boolean all) {
        if (wanted <= 0) return 0;
        if (!enabled) return wanted;
        int granted = resting() ? 0
                : Math.max(0, Math.min(wanted, most() - playing - queuedNow.get() - queuedBefore.get()));
        if (all && granted < wanted) granted = 0;
        if (granted > 0) queuedNow.addAndGet(granted);
        if (granted < wanted) leftOut.addAndGet(wanted - granted);
        return granted;
    }

    /** Forgets what it knew, when the sound engine starts over (Directional Audio may have been switched). */
    public static void reset() {
        headphones = -1;
        restUntil = 0L;
        playing = echoes = blasts = 0;
        queuedNow.set(0);
        queuedBefore.set(0);
        java.util.Arrays.fill(KIND, GAME);
    }
}
