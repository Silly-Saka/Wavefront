package wavefront.mc;

import org.lwjgl.openal.AL10;

/**
 * Gives a sound's source a size. The audio library treats every sound as a point unless told
 * otherwise, and a point a block to one side is heard in that ear alone, all of it. A real
 * source that is big compared with how far away it is (the rain falling around you, a
 * lightning bolt) spreads round the head instead, and so does it here.
 */
public final class SourceSize {
    private SourceSize() {}

    /**
     * A rain sound stands for the rain over the area around it: about this far each way, in
     * blocks. The game picks about seven spots a second from the 21 by 21 blocks around the
     * listener, and each is heard for about a second, so each stands for some sixty square
     * blocks: a circle about four and a half blocks across each way.
     */
    public static final float RAIN = 4f;
    /** A lightning bolt is tens of blocks long; heard from closer than about this, it is all round. */
    public static final float THUNDER = 24f;

    /** The audio library's name for a source's size (AL_EXT_SOURCE_RADIUS). */
    private static final int AL_SOURCE_RADIUS = 0x1031;
    private static volatile int supported = -1;
    /** Switched off only by the listening test, to compare. */
    public static volatile boolean enabled = true;

    /** The audio library's name for "is Directional Audio (its headphone mode) on" (ALC_HRTF_SOFT). */
    private static final int ALC_HRTF_SOFT = 0x1992;

    /**
     * Sets the size of an audio source, in blocks. Does nothing if the audio library cannot.
     *
     * Not with Directional Audio on: that already gives each ear a believable share, and there
     * a big source the listener is inside (lightning a few blocks away, 24 across) came out
     * about 10 dB louder than without (measured in the listening test), loud enough to set off
     * the game's loudness limiter, which then turns everything down and up again: sound cutting
     * in and out.
     */
    public static void set(int source, float radius) {
        try {
            if (supported < 0) supported = !AL10.alIsExtensionPresent("AL_EXT_SOURCE_RADIUS") ? 0 : headphoneMode() ? 2 : 1;
            if (supported == 0 || source <= 0) return;
            if (supported == 2) radius = 0f;
            AL10.alSourcef(source, AL_SOURCE_RADIUS, enabled ? Math.max(0f, radius) : 0f);
            AL10.alGetError(); // a refused size just leaves the sound a point
        } catch (Throwable ignored) {
            supported = 0;
        }
    }

    /** Whether Directional Audio is on. Asked of the audio library, on the thread that plays sounds. */
    public static boolean headphoneMode() {
        try {
            long context = org.lwjgl.openal.ALC10.alcGetCurrentContext();
            if (context == 0L) return false;
            long device = org.lwjgl.openal.ALC10.alcGetContextsDevice(context);
            return device != 0L && org.lwjgl.openal.ALC10.alcGetInteger(device, ALC_HRTF_SOFT) == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Forgets what it knew about the audio library, when the sound engine starts over. */
    public static void reset() {
        supported = -1;
    }
}
