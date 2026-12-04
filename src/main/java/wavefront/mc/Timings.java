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

    /** The mod's part of a game tick is over. */
    public static void tickEnds() {
        long now = System.nanoTime();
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

            if (chosen.showTimings) {
                String quality = !chosen.autoQuality ? "off" : level == 0 ? "full" : level == 1 ? "lighter" : "lightest";
                Platform.tell(Component.literal(String.format(
                        "Wavefront | game thread %.1f ms a tick (worst %.1f) | %d sounds, %.1f ms each, %d cut short | bass run %.0f ms | background %.0f%% of CPU | %d fps | automatic quality: %s",
                        gameMs, worst, sounds, soundMs, cutShort, BassLayer.lastMillis, busy * 100, fps, quality)), true);
            }
        } catch (Throwable ignored) {
            // measuring must never get in the way of the thing being measured
        }
    }
}
