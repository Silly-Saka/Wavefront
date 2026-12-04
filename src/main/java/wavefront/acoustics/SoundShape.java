package wavefront.acoustics;

/**
 * Measures what a sound is like from its recording, so the mod can tell a bang from other
 * sounds by listening to it rather than by reading its name.
 *
 * Three things make a bang: it is sudden (full loudness almost at once), it has bass (the low
 * rumble is what rolls round a room afterwards), and it is powerful. A footstep is sudden but
 * has little bass; a growl or a horn has bass but builds up slowly; an explosion has all three.
 *
 * One kind of sound this cannot judge is a long rumble such as thunder heard from far off: it
 * swells instead of cracking, so it does not measure as sudden. Those are still known by name
 * (see BlastWave).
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
     * How powerful a sound's bass has to be before it counts as a bang at all, and at which it
     * fully counts. In between it counts for part. "Power" here is the bass loudness of the
     * recording (0..1; a full-scale 60 Hz tone is about 0.65) times the volume the game plays
     * it at. Recordings are all made about equally loud, so the volume is the game's only way
     * of saying that an explosion is a bigger thing than a chest lid: it plays the first at 4
     * and the second at 0.5.
     *
     * Set from measurements of all 4,319 of the game's own sounds (Minecraft 1.21.11): its four
     * explosion recordings have a bass of 0.21 to 0.25, so 0.82 to 1.0 at their volume of 4.
     * Other bass, for comparison, before volume: a zombie pounding on a wooden door 0.25 to
     * 0.30, a note block's bass drum 0.17, a chest lid 0.14, a footstep on stone 0.02. Those
     * are played at lower volumes, so the door and the drum come out as part-bangs at most
     * and the others as none.
     */
    public static final double POWER_QUIET = 0.4, POWER_LOUD = 0.8;
    /**
     * No volume counts for more than this, which is an explosion's. The game plays a few sounds
     * far louder only so that they are heard a long way off (a raid horn at 64), and that does
     * not make them bangs: without this limit, one of the four raid horn recordings and one of
     * the eight goat horns measured as part-bangs.
     */
    public static final double VOLUME_MOST = 4.0;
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

        /** How much of a bang this sound is when played at the given volume: 0 for none, 1 for fully. */
        public double bang(float volume) {
            double power = bass * Math.max(0.0, Math.min(VOLUME_MOST, volume));
            return sudden() * clamp((power - POWER_QUIET) / (POWER_LOUD - POWER_QUIET));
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
