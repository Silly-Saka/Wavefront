package wavefront.acoustics;

/**
 * Sound crossing hills that lie between a far source and the listener.
 *
 * The ground along the straight line is given as a height profile. The way the sound takes over
 * it is the tightest path from source to listener that stays above the ground, like a string
 * pulled taut over the hills: the upper convex hull of the profile. Each hill top the string
 * touches is an edge the sound bends round, and the extra length of the string over the straight
 * line is the detour, which goes into the usual edge formula ({@link Diffraction}). A string
 * touching several tops, or a long flat top, is a thick barrier and shadows more.
 *
 * Pure maths, so the self-test can check it.
 */
public final class Ridge {
    private Ridge() {}

    /** What the hills do to the sound, or null when the straight line clears them. */
    public static final class Crossing {
        /** Extra path length over the straight line, in blocks. */
        public final double detour;
        /** How many hill tops the sound bends over. */
        public final int bends;
        /** Distance between the first and last top, in blocks (0 for one). */
        public final double span;
        /** How far along (horizontally, from the listener) the nearest top is, and its height. */
        public final double nearestAlong, nearestHeight;

        Crossing(double detour, int bends, double span, double nearestAlong, double nearestHeight) {
            this.detour = detour;
            this.bends = bends;
            this.span = span;
            this.nearestAlong = nearestAlong;
            this.nearestHeight = nearestHeight;
        }

        /** Loss in dB for each band. */
        public double[] lossDb() {
            return Diffraction.lossDb(detour, bends, span);
        }
    }

    /**
     * @param length      horizontal distance from listener to source, in blocks
     * @param fromHeight  the listener's height
     * @param toHeight    the source's height
     * @param along       horizontal distance of each ground sample from the listener, increasing
     * @param ground      ground height at each sample; NaN where it is not known
     * @param count       how many samples there are
     */
    public static Crossing over(double length, double fromHeight, double toHeight, double[] along, double[] ground, int count) {
        if (length <= 1e-6 || count <= 0) return null;
        // Upper hull, built left to right (listener to source).
        double[] ht = new double[count + 2];
        double[] hy = new double[count + 2];
        int n = 0;
        ht[n] = 0;
        hy[n] = fromHeight;
        n++;
        for (int i = 0; i <= count; i++) {
            double t, y;
            if (i == count) {
                t = length;
                y = toHeight;
            } else {
                t = along[i];
                y = ground[i];
                if (Double.isNaN(y) || t <= 0 || t >= length) continue;
            }
            // Drop the last point while it lies on or under the line from the one before it to this one.
            while (n >= 2 && cross(ht[n - 2], hy[n - 2], ht[n - 1], hy[n - 1], t, y) >= 0) n--;
            ht[n] = t;
            hy[n] = y;
            n++;
        }
        if (n <= 2) return null; // only the two ends: the line is clear

        double path = 0;
        for (int i = 1; i < n; i++) path += Math.hypot(ht[i] - ht[i - 1], hy[i] - hy[i - 1]);
        double straight = Math.hypot(length, toHeight - fromHeight);
        double detour = Math.max(0, path - straight);
        if (detour <= 1e-9) return null;
        int bends = n - 2;
        double span = 0;
        for (int i = 2; i < n - 1; i++) span += Math.hypot(ht[i] - ht[i - 1], hy[i] - hy[i - 1]);
        return new Crossing(detour, bends, span, ht[1], hy[1]);
    }

    /** Positive when c lies above the line from a to b (a left turn going left to right). */
    private static double cross(double at, double ay, double bt, double by, double ct, double cy) {
        return (bt - at) * (cy - ay) - (by - ay) * (ct - at);
    }
}
