package wavefront.config;

/**
 * Decides, once a second, whether the mod should run lighter for a while. It goes by what the
 * mod itself is costing, never by the frame rate alone: a low frame rate that the mod is not
 * causing (chunks loading, shaders) would not be helped by worse sound.
 *
 * It steps down quickly and back up slowly. If stepping back up brings the trouble straight
 * back, it waits twice as long before trying again, so the sound does not keep changing.
 */
public final class AutoQuality {
    /** 0: as chosen. 1: no heavier than the Balanced preset. 2: no heavier than Performance. */
    public static final int FULL = 0, LIGHTER = 1, LIGHTEST = 2;

    /**
     * One second of measurements.
     *
     * @param gameMs    time the mod took on the game's own thread, per tick, on average (milliseconds).
     *                  This comes straight out of the time available for drawing frames.
     * @param gameMsMax the longest it took in any one tick
     * @param busy      how much of the whole processor the mod's background work used (0 to 1)
     * @param fps       frames per second, or 0 if unknown
     * @param fpsWanted the frame rate that counts as enough: the game's frame limit, or 60 if that is higher
     */
    public record Second(double gameMs, double gameMsMax, double busy, int fps, int fpsWanted) {}

    /** The mod is in the way when it takes this long on the game's thread per tick... */
    public static final double GAME_MS_HIGH = 3.0;
    /** ...or this long in a single tick (one frame at 60 a second is 16.7 ms)... */
    public static final double GAME_MS_MAX_HIGH = 15.0;
    /** ...or when frames are short of what is wanted by this share while the mod's background work uses this much of the processor. */
    public static final double FPS_SHORT = 0.9, BUSY_HIGH = 0.15;
    /** It is in the clear when it takes less than this per tick and none of the above applies. */
    public static final double GAME_MS_LOW = 1.5;
    /** Seconds of trouble before stepping down, and of calm before stepping back up. */
    public static final int SECONDS_DOWN = 2, SECONDS_UP = 10;
    /** The wait before stepping back up doubles each time it goes wrong, up to this. */
    public static final int LONGEST_WAIT = 160;
    /** A step up that is followed by trouble within this many seconds counts as having gone wrong. */
    public static final int TOO_SOON = 30;

    private int level, trouble, calm, wait = SECONDS_UP, sinceUp = Integer.MAX_VALUE / 2;

    public int level() {
        return level;
    }

    /** How many calm seconds it currently takes to step back up. */
    public int waitSeconds() {
        return wait;
    }

    public static boolean inTheWay(Second s) {
        if (s.gameMs >= GAME_MS_HIGH || s.gameMsMax >= GAME_MS_MAX_HIGH) return true;
        return s.fps > 0 && s.fps < s.fpsWanted * FPS_SHORT && s.busy >= BUSY_HIGH;
    }

    public static boolean inTheClear(Second s) {
        return !inTheWay(s) && s.gameMs < GAME_MS_LOW;
    }

    /** Takes one second of measurements and returns the level to use from now on. */
    public int next(Second s) {
        if (sinceUp < Integer.MAX_VALUE / 2) sinceUp++;
        if (inTheWay(s)) {
            calm = 0;
            if (++trouble >= SECONDS_DOWN && level < LIGHTEST) {
                level++;
                trouble = 0;
                if (sinceUp <= TOO_SOON) wait = Math.min(LONGEST_WAIT, wait * 2); // stepping up was a mistake: be slower next time
                sinceUp = Integer.MAX_VALUE / 2;
            }
        } else {
            trouble = 0;
            if (inTheClear(s)) {
                if (++calm >= wait && level > FULL) {
                    level--;
                    calm = 0;
                    sinceUp = 0;
                }
            } else {
                calm = 0;
            }
            if (sinceUp == 2 * TOO_SOON) wait = SECONDS_UP; // the last step up has held: back to the normal wait
        }
        return level;
    }

    /** Back to full quality with nothing remembered, for when the setting is switched off. */
    public void reset() {
        level = FULL;
        trouble = 0;
        calm = 0;
        wait = SECONDS_UP;
        sinceUp = Integer.MAX_VALUE / 2;
    }
}
