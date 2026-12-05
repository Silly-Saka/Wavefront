package wavefront.acoustics;

/**
 * Plain left-right panning, as headphones get with Directional Audio off: a sound is shared
 * between the two ears by how far to one side it is, keeping its total power the same.
 */
public final class Panning {
    private Panning() {}

    /** How many fixed places between full left and full right a sound can be put. */
    public static final int STEPS = 9;

    /** Which of the {@link #STEPS} places suits a sound this far to the side (-1 full left, 1 full right). */
    public static int step(double side) {
        double s = Math.max(-1.0, Math.min(1.0, side));
        return (int) Math.round((s + 1.0) / 2.0 * (STEPS - 1));
    }

    /** How far to the side a place is, from -1 (full left) to 1 (full right). */
    public static double side(int step) {
        return step * 2.0 / (STEPS - 1) - 1.0;
    }

    /** {left, right} amplitude for a place: equal power, so the sound is as loud wherever it is put. */
    public static double[] gains(int step) {
        double angle = (side(step) + 1.0) * Math.PI / 4.0;
        return new double[]{Math.cos(angle), Math.sin(angle)};
    }

    /**
     * As {@link #sideOf}, for a sound that is not a point but spread over {@code radius} blocks
     * round where it is placed (a rain sound stands for the rain round it). Close by it reaches
     * round both sides of the head, so it is put nearer the middle: at its own radius about 70 %
     * of the way out, far away all the way.
     */
    public static double sideOf(double dx, double dz, double yawDegrees, double radius) {
        double d = Math.sqrt(dx * dx + dz * dz);
        double narrowing = radius <= 0 ? 1.0 : d / Math.sqrt(d * d + radius * radius);
        return sideOf(dx, dz, yawDegrees) * narrowing;
    }

    /**
     * How far to the side a sound at (dx, dz) from the listener is, for a listener facing yaw
     * degrees (Minecraft's: 0 faces +z, 90 faces -x). Only the level direction counts: in front
     * and behind sound the same, as they do with Directional Audio off.
     */
    public static double sideOf(double dx, double dz, double yawDegrees) {
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 1e-6) return 0.0;
        double yaw = Math.toRadians(yawDegrees);
        // The listener's right hand: facing +z (yaw 0) it points to -x.
        double rx = -Math.cos(yaw), rz = -Math.sin(yaw);
        return (dx * rx + dz * rz) / length;
    }
}
