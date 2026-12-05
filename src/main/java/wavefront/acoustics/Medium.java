package wavefront.acoustics;

/**
 * Something sound travels through: air, water or lava. Two numbers describe it for this mod:
 * how fast sound moves in it, and how dense it is. Their product, the acoustic impedance, sets
 * how much sound gets across when one medium meets another.
 */
public final class Medium {
    public final String name;
    /** Speed of sound in blocks (metres) per second. */
    public final double speed;
    /** Density in kg per cubic metre. */
    public final double density;

    public static final Medium AIR = new Medium("air", Bands.SPEED_OF_SOUND, 1.204);

    public Medium(String name, double speed, double density) {
        this.name = name;
        this.speed = speed;
        this.density = density;
    }

    public double impedance() {
        return speed * density;
    }

    /**
     * Loss in dB for sound crossing straight through the boundary between two media. Only the
     * share 4*Z1*Z2 / (Z1 + Z2)^2 of the energy gets across; the rest bounces back. Between air
     * and water that share is about a thousandth, 29.4 dB, the same in either direction.
     */
    public static double crossingLossDb(Medium a, Medium b) {
        double za = a.impedance(), zb = b.impedance();
        return 10.0 * Math.log10((za + zb) * (za + zb) / (4.0 * za * zb));
    }

    /** The most a slanting crossing adds to a straight-on one, in dB, however shallow the angle. */
    public static final double MOST_EXTRA_FOR_ANGLE_DB = 25.0;

    /**
     * As {@link #crossingLossDb(Medium, Medium)}, for a path meeting the surface at a slant.
     * {@code cosine} is the cosine of the angle between the path and the surface's normal on the
     * slower side (1 straight on, 0 skimming along it); for a level water surface, how steeply the
     * path runs up or down. Sound bends as it crosses (Snell's law), and on the slow side only a
     * narrow cone gets across at all: from air into water everything more than about 13 degrees
     * from straight down is turned back, which is why someone under water hears a boat clearly
     * only when it is nearly overhead. The share that gets across is
     * 4 Z1 Z2 cos1 cos2 / (Z2 cos1 + Z1 cos2)^2, the same in both directions. Past the cone the
     * loss is capped at {@link #MOST_EXTRA_FOR_ANGLE_DB} more than straight on, since a surface
     * is never perfectly flat (waves, the edges of blocks).
     */
    public static double crossingLossDb(Medium a, Medium b, double cosine) {
        double straight = crossingLossDb(a, b);
        Medium slow = a.speed <= b.speed ? a : b, fast = slow == a ? b : a;
        double cosSlow = Math.max(0.0, Math.min(1.0, Math.abs(cosine)));
        double sinFast = fast.speed / slow.speed * Math.sqrt(1.0 - cosSlow * cosSlow);
        if (sinFast >= 1.0) return straight + MOST_EXTRA_FOR_ANGLE_DB;
        double cosFast = Math.sqrt(1.0 - sinFast * sinFast);
        double zs = slow.impedance(), zf = fast.impedance();
        double share = 4.0 * zs * zf * cosSlow * cosFast / Math.pow(zf * cosSlow + zs * cosFast, 2);
        if (share <= 0) return straight + MOST_EXTRA_FOR_ANGLE_DB;
        return Math.min(straight + MOST_EXTRA_FOR_ANGLE_DB, -10.0 * Math.log10(share));
    }
}
