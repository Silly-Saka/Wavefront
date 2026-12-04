package wavefront.acoustics;

/**
 * Whether a sound can be heard at all from where the listener is, going by the game's own rule
 * for how far a sound carries. Used to leave alone the sounds that could not be heard however
 * they travelled, so no work is spent on them: rain on the surface far above a mine, say.
 */
public final class Earshot {
    private Earshot() {}

    /**
     * A short sound made a little out of earshot may still be heard if the listener is moving
     * towards it while it lasts. This many blocks are allowed for that.
     */
    public static final double MARGIN = 6.0;

    /**
     * A sound played at this volume or more is one the game means to be heard from any
     * distance. Thunder is played at 10,000; an explosion, for comparison, at 4.
     */
    public static final float EVERYWHERE = 64f;

    /**
     * How far a sound carries, in blocks. The game's rule: its reach (16 blocks unless the
     * sound says otherwise) times the volume it is played at, and never less than its reach.
     *
     * @param volume the volume the sound is played at
     * @param reach  how far the sound carries at volume 1, in blocks
     */
    public static double carries(float volume, double reach) {
        return Math.max(16.0, reach) * Math.max(volume, 1f);
    }

    /**
     * True if a one-off sound this far away (in a straight line, which is the shortest way
     * there is) could not be heard at all. Not for sounds that last or move: the listener or
     * the sound may come into range later.
     */
    public static boolean outOf(double distance, float volume, double reach) {
        return distance > carries(volume, reach) + MARGIN;
    }

    /** True for sounds the game plays to be heard from any distance, such as thunder. */
    public static boolean heardEverywhere(float volume) {
        return volume >= EVERYWHERE;
    }
}
