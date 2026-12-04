package wavefront.acoustics;

/**
 * Measures what a sound is like from its recording, so the mod can tell a bang from other
 * sounds by listening to it rather than by reading its name.
 *
 * Three things make a bang: it is sudden (full loudness almost at once), it has bass (the low
 * rumble is what rolls round a room afterwards), and it is loud. A footstep is sudden but has
 * little bass and is quiet; a growl has bass but builds up slowly; an explosion has all three.
 */
public final class SoundShape {
    private SoundShape() {}

    /** A recording that reaches its loudest within this long (seconds) is fully sudden. */
    public static final double ATTACK_FAST = 0.008;
    /** One that takes this long or longer is not sudden at all. */
    public static final double ATTACK_SLOW = 0.040;
    /** Bass is what lies under this many hertz: the part the mod's bass channel carries. */
    public static final double BASS_HERTZ = 200.0;
    /** Bass is added up over this long (seconds) from where the sound starts. */
    public static final double WINDOW = 0.25;
    /**
     * Bass loudness (0..1, a full-scale 60 Hz tone is 0.7) under which a sound is no bang at
     * all, and at which it is fully one. In between it counts for part. Set from measurements
     * of the game's own sounds: its explosions come out between 0.14 and 0.30, a footstep on
     * stone or the click of a button under 0.01.
     */
    public static final double BASS_QUIET = 0.03, BASS_LOUD = 0.10;
    /** A recording never louder than this (of full scale) is treated as silence. */
    private static final double SILENT = 0.01;

    /**
     * What one sound file is like.
     *
     * @param peak   its loudest moment, 0..1 of full scale
     * @param attack seconds from first becoming audible to nearly its loudest
     * @param bass   loudness of its bass over the first quarter second, 0..1
     */
    public record Measure(double peak, double attack, double bass) {
        /** How sudden: 1 for a crack, 0 for a sound that swells. */
        public double sudden() {
            return clamp((ATTACK_SLOW - attack) / (ATTACK_SLOW - ATTACK_FAST));
        }

        /**
         * How much of a bang this sound is when played at the given volume: 0 for none, 1 for
         * fully. (A volume above 1 makes a sound carry further in the game, not play louder,
         * so it counts as 1.)
         */
        public double bang(float volume) {
            double loudBass = bass * Math.max(0.0, Math.min(1.0, volume));
            return sudden() * clamp((loudBass - BASS_QUIET) / (BASS_LOUD - BASS_QUIET));
        }
    }

    /** A recording with nothing in it. */
    public static final Measure SILENCE = new Measure(0, 1, 0);

    /**
     * Measures a recording.
     *
     * @param samples  the recording, 16-bit; with two channels they take turns (left, right, left ...)
     * @param channels 1 or 2
     * @param rate     samples per second for each channel
     */
    public static Measure measure(short[] samples, int channels, int rate) {
        if (samples == null || channels < 1 || rate < 1000) return SILENCE;
        int frames = samples.length / channels;
        if (frames < 8) return SILENCE;

        // One channel, -1..1.
        float[] mono = new float[frames];
        float peak = 0f;
        for (int i = 0; i < frames; i++) {
            float sum = 0f;
            for (int c = 0; c < channels; c++) sum += samples[i * channels + c];
            float v = sum / (channels * 32768f);
            mono[i] = v;
            float a = Math.abs(v);
            if (a > peak) peak = a;
        }
        if (peak < SILENT) return SILENCE;

        // Loudness in steps of a thousandth of a second: the loudest sample in each.
        int step = Math.max(1, rate / 1000);
        int blocks = (frames + step - 1) / step;
        float[] loud = new float[blocks];
        for (int i = 0; i < frames; i++) {
            float a = Math.abs(mono[i]);
            int b = i / step;
            if (a > loud[b]) loud[b] = a;
        }
        // Attack: from a tenth of the loudest to seven tenths of it.
        int heard = -1, nearlyFull = -1;
        for (int b = 0; b < blocks && nearlyFull < 0; b++) {
            if (heard < 0 && loud[b] >= 0.1f * peak) heard = b;
            if (loud[b] >= 0.7f * peak) nearlyFull = b;
        }
        if (heard < 0) heard = 0;
        if (nearlyFull < heard) nearlyFull = heard;
        double attack = (nearlyFull - heard) * (double) step / rate;

        // Bass: everything above BASS_HERTZ filtered away (two gentle filters one after the
        // other), then its strength added up over the window. The filter runs from the very
        // start of the recording so it has settled by the time the sound begins.
        double k = 1.0 - Math.exp(-2.0 * Math.PI * BASS_HERTZ / rate);
        int from = heard * step;
        int window = (int) (WINDOW * rate);
        int to = Math.min(frames, from + window);
        double one = 0, two = 0, energy = 0;
        for (int i = 0; i < to; i++) {
            one += k * (mono[i] - one);
            two += k * (one - two);
            if (i >= from) energy += two * two;
        }
        // Over the whole window, even if the recording is shorter: a blip has less in it than a boom.
        double bass = Math.sqrt(energy / window);

        return new Measure(peak, attack, bass);
    }

    private static double clamp(double v) {
        return v < 0 ? 0 : v > 1 ? 1 : v;
    }
}
