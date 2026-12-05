package wavefront.mc;

import com.redsmods.wavefront.config.Config;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import wavefront.config.AutoQuality;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Keeps count of what the mod costs: time on the game's own thread, which comes straight out of
 * the frame rate, and background work on other processor cores, which only matters when the
 * processor is full. Once a second the figures are shown (Show Timings) and handed to
 * {@link AutoQuality}, which may tell the mod to run lighter for a while (Automatic Quality).
 */
public final class Timings {
    private Timings() {}

    // Game thread only.
    private static long tickBegan, secondBegan;
    private static double tickTotalMs, tickWorstMs;
    private static int ticks;
    private static final AutoQuality AUTO = new AutoQuality();

    // Added to from the worker threads.
    private static final AtomicLong BACKGROUND_NANOS = new AtomicLong(), SOUND_NANOS = new AtomicLong();
    private static final AtomicInteger SOUNDS = new AtomicInteger(), CUT_SHORT = new AtomicInteger();

    /** The mod's part of a game tick starts. */
    public static void tickBegins() {
        tickBegan = System.nanoTime();
    }

    // Does the audio keep up? The audio device's clock counts the sound actually mixed; when the
    // mixing cannot keep up, it falls behind the real clock. Looked at every 5 ticks (a quarter of
    // a second); the worst quarter of each second is shown. Game thread only.
    private static long audioWallAt, audioClockAt;
    private static int audioTicks;
    private static double audioWorst = 1.0;
    /** Audio sources playing, counted by the per-tick reverb pass. */
    public static volatile int voices;

    private static void audioSample(long now) {
        if (!SoundClock.exact()) return;
        if (++audioTicks < 5 && audioWallAt != 0L) return;
        audioTicks = 0;
        long clock = SoundClock.now();
        if (audioWallAt != 0L && clock != 0L && now > audioWallAt) {
            double ratio = (clock - audioClockAt) / (double) (now - audioWallAt);
            if (ratio > 0) audioWorst = Math.min(audioWorst, ratio);
            Voices.audioKeptUp(ratio);
        }
        audioWallAt = now;
        audioClockAt = clock;
    }

    /** The mod's part of a game tick is over. */
    public static void tickEnds() {
        long now = System.nanoTime();
        audioSample(now);
        double ms = (now - tickBegan) / 1e6;
        tickTotalMs += ms;
        tickWorstMs = Math.max(tickWorstMs, ms);
        ticks++;
        if (secondBegan == 0L) secondBegan = now;
        if (now - secondBegan >= 1_000_000_000L) second(now);
    }

    /** One sound has been worked out on a worker thread. cutShort: it ran out of time before every route was found. */
    public static void sound(long nanos, boolean cutShort) {
        SOUND_NANOS.addAndGet(nanos);
        BACKGROUND_NANOS.addAndGet(nanos);
        SOUNDS.incrementAndGet();
        if (cutShort) CUT_SHORT.incrementAndGet();
    }

    // A round: the background work on every sound that came in since the last one. Game thread only.
    private static long roundBegan;
    private static double roundWorstMs, lastRoundMs;

    /** A round of background work on the waiting sounds starts. */
    public static void roundBegins() {
        roundBegan = System.nanoTime();
    }

    /** That round is over: every sound in it has been worked out and is ready to play. */
    public static void roundEnds() {
        if (roundBegan == 0L) return;
        lastRoundMs = (System.nanoTime() - roundBegan) / 1e6;
        roundWorstMs = Math.max(roundWorstMs, lastRoundMs);
        roundBegan = 0L;
    }

    /** How long the last round took, in milliseconds. */
    public static double lastRoundMillis() {
        return lastRoundMs;
    }

    /** Other background work, such as a run of the bass simulation. */
    public static void background(long nanos) {
        BACKGROUND_NANOS.addAndGet(nanos);
    }

    private static void second(long now) {
        double seconds = (now - secondBegan) / 1e9;
        double gameMs = ticks == 0 ? 0 : tickTotalMs / ticks, worst = tickWorstMs;
        int sounds = SOUNDS.getAndSet(0), cutShort = CUT_SHORT.getAndSet(0);
        double soundMs = sounds == 0 ? 0 : SOUND_NANOS.getAndSet(0) / 1e6 / sounds;
        if (sounds == 0) SOUND_NANOS.set(0);
        int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
        double busy = Math.min(1.0, BACKGROUND_NANOS.getAndSet(0) / 1e9 / seconds / cores);
        double rounds = roundWorstMs;
        roundWorstMs = 0;
        double audio = audioWorst;
        audioWorst = 1.0;
        secondBegan = now;
        tickTotalMs = 0;
        tickWorstMs = 0;
        ticks = 0;

        try {
            Minecraft client = Minecraft.getInstance();
            Config chosen = Config.chosen();
            int fps = client.getFps();
            int limit = client.options.framerateLimit().get();
            int wanted = Math.min(60, limit > 0 ? limit : 60);
            int level = 0;
            if (chosen.autoQuality) {
                level = AUTO.next(new AutoQuality.Second(gameMs, worst, busy, fps, wanted));
            } else {
                AUTO.reset();
            }
            Config.setAutoLevel(level);

            Voices.forTimings = chosen.showTimings;
            if (chosen.showTimings) {
                String quality = !chosen.autoQuality ? "off" : level == 0 ? "full" : level == 1 ? "lighter" : "lightest";
                // Most useful first. A part that does not fit across the screen is left out (a shorter one after it may still fit),
                // since the line above the hotbar cannot wrap.
                String[] parts = {
                        "Wavefront",
                        // Below 100%, the audio is not being mixed fast enough: heard as stutter.
                        (SoundClock.exact() ? String.format("audio %.0f%%, ", Math.min(100.0, audio * 100)) : "")
                                + voices + " voices" + (Voices.echoes + Voices.blasts > 0 ? " (" + (Voices.echoes + Voices.blasts) + " echoes)" : "")
                                + (Voices.resting() ? " resting" : ""),
                        // With many playing, what most of them are.
                        voices >= 40 ? "most: " + Voices.most(3) : "",
                        LocalAir.describe(),
                        String.format("game %.1f ms/tick (worst %.1f)", gameMs, worst),
                        String.format("%d sounds, %.1f ms each, %d cut short", sounds, soundMs, cutShort),
                        String.format("held %.0f ms", SoundRhythm.holdMillis()),
                        String.format("rounds %.0f ms", rounds),
                        String.format("bass %.0f ms", BassLayer.lastMillis),
                        String.format("CPU %.0f%%", busy * 100),
                        fps + " fps",
                        "auto quality " + quality};
                int room = client.getWindow().getGuiScaledWidth() - 16;
                String line = parts[0];
                for (int i = 1; i < parts.length; i++) {
                    if (parts[i].isEmpty()) continue;
                    String longer = line + " | " + parts[i];
                    if (client.font.width(longer) > room) continue; // left out, but a shorter part after it may still fit
                    line = longer;
                }
                Platform.tell(Component.literal(line), true);
            }
        } catch (Throwable ignored) {
            // measuring must never get in the way of the thing being measured
        }
    }
}
