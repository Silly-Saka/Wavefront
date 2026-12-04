package wavefront.acoustics;

/**
 * The blast wave: what a loud bang does in a tunnel or a room. In the open a bang is over at
 * once. Between walls its low rumble cannot spread out, so it stays strong and keeps arriving
 * for a few tenths of a second, which is heard as the bang rolling towards you.
 *
 * The wave simulation says how much bass keeps arriving, and when. This class turns that into
 * a few extra bass-only copies of the sound, each a little later than the last.
 */
public final class BlastWave {
    private BlastWave() {}

    /** A copy quieter than this (as a factor of the sound's unblocked loudness) is not worth a sound channel. */
    public static final double QUIETEST = 0.05;
    /** Nor is one quieter than this share of the bang's own bass (14 dB under it): it would not be noticed behind the bang. */
    public static final double FAINTEST_SHARE = 0.2;
    /** No single copy is louder than the bang's own bass, and all of them together add at most this much energy on top of it (1.5 is 4 dB in all). */
    public static final double MOST_ENERGY = 1.5;
    /**
     * On open flat ground a little energy still turns up late: the simulation's own edges send a
     * trace of it back. Away from those edges it was measured at up to 13 percent of the early
     * energy, so this much is taken off every stretch before anything is made of it, and open
     * ground comes out as exactly none. A long straight tunnel with open ends comes out as none
     * too: the bang goes by once and is gone. It takes a dead end, a bend or a room to send it back.
     */
    public static final double OPEN_FLOOR = 0.15;
    /** Sounds at least this loud count as bangs whatever they are called. Explosions are 4. */
    public static final float LOUD = 4f;

    /**
     * True if this sound is a bang: by name for the game's own explosions, thunder and firework
     * blasts, and by loudness for anything else, including sounds added by other mods.
     *
     * @param name   the sound's name, such as "minecraft:entity.generic.explode"
     * @param volume the volume the sound is played at
     * @param brief  false for music, looping sounds and sounds that follow their source
     */
    public static boolean isBlast(String name, float volume, boolean brief) {
        if (!brief) return false;
        String n = name == null ? "" : name.toLowerCase(java.util.Locale.ROOT);
        if (n.contains("explode") || n.contains("explosion") || n.contains("thunder")
                || n.contains("large_blast") || n.endsWith(".blast") || n.contains("blast_far")) return volume >= 1f;
        return volume >= LOUD;
    }

    /**
     * How loud each extra copy should be on the bass channel, as a factor of the sound's
     * unblocked loudness. One entry per stretch of time; 0 means leave that copy out.
     *
     * @param late     energy arriving in each later stretch as a share of the early energy; null if unknown
     * @param bass     how loud the sound's own bass is at the listener, same scale
     * @param strength 0 for none, 1 for what the simulation found
     */
    public static float[] copies(double[] late, double bass, double strength) {
        float[] out = new float[late == null ? 0 : late.length];
        if (late == null || bass <= 0 || strength <= 0) return out;
        double total = 0;
        double[] level = new double[late.length];
        for (int k = 0; k < late.length; k++) {
            double share = late[k] != late[k] ? 0 : Math.max(0.0, Math.min(1.0, late[k] - OPEN_FLOOR));
            level[k] = Math.sqrt(share) * bass * Math.min(strength, 2.0);
            total += level[k] * level[k];
        }
        // Too much in all: bring every copy down by the same amount.
        double most = MOST_ENERGY * bass * bass;
        double scale = total > most ? Math.sqrt(most / total) : 1.0;
        for (int k = 0; k < late.length; k++) {
            double l = Math.min(bass, level[k] * scale);
            out[k] = l >= QUIETEST && l >= FAINTEST_SHARE * bass ? (float) l : 0f;
        }
        return out;
    }
}
