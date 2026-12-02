package wavefront.acoustics;

/**
 * Doppler shift for live voices. Game sounds are whole recordings, so the audio engine can
 * shift them freely. A voice arrives a fiftieth of a second at a time, and that changes things:
 * played faster than it arrives, it runs out. So the shift is worked out here, where it can be
 * eased off before the waiting audio is used up.
 */
public final class VoiceDoppler {
    private VoiceDoppler() {}

    /** No voice is shifted by more than this either way. */
    public static final double LOWEST = 0.7, HIGHEST = 1.4;
    /** A rise in pitch is applied in full with this many pieces of voice waiting, and not at all with {@link #EMPTY}. */
    static final int COMFORTABLE = 4, EMPTY = 1;
    /** A drop in pitch is applied in full up to this many pieces waiting, and not at all at {@link #PILED_UP}. */
    static final int ROOMY = 8, PILED_UP = 14;
    /** A jump faster than this, in blocks per second, is a teleport, not movement. */
    private static final double MAX_SPEED = 120.0;

    /**
     * The textbook Doppler factor: 1 for no change, above 1 for a higher pitch.
     * Only the part of each speed that points along the line between the two counts.
     *
     * @param strength 1 for the real amount; the speeds are multiplied by it
     */
    public static double pitch(double[] listener, double[] source, double[] listenerVelocity, double[] sourceVelocity,
                               double speedOfSound, double strength) {
        double dx = listener[0] - source[0], dy = listener[1] - source[1], dz = listener[2] - source[2];
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (distance < 0.05 || speedOfSound <= 0 || strength <= 0) return 1.0;
        dx /= distance;
        dy /= distance;
        dz /= distance;
        // Speeds along the line from the speaker to the listener. For the speaker, positive is approaching.
        double limit = 0.9 * speedOfSound;
        double listenerAlong = clamp((listenerVelocity[0] * dx + listenerVelocity[1] * dy + listenerVelocity[2] * dz) * strength, -limit, limit);
        double sourceAlong = clamp((sourceVelocity[0] * dx + sourceVelocity[1] * dy + sourceVelocity[2] * dz) * strength, -limit, limit);
        return clamp((speedOfSound - listenerAlong) / (speedOfSound - sourceAlong), LOWEST, HIGHEST);
    }

    /**
     * Eases a shift off according to how much voice is waiting to be played. Playing faster
     * uses the waiting audio up, so a rise in pitch fades out as it runs low; playing slower
     * lets it pile up, so a drop fades out as it grows.
     *
     * @param waiting pieces of voice queued but not yet played
     */
    public static double guarded(double pitch, int waiting) {
        if (pitch > 1.0) {
            double share = clamp((waiting - EMPTY) / (double) (COMFORTABLE - EMPTY), 0, 1);
            return 1.0 + (pitch - 1.0) * share;
        }
        double share = clamp((PILED_UP - waiting) / (double) (PILED_UP - ROOMY), 0, 1);
        return 1.0 + (pitch - 1.0) * share;
    }

    /**
     * Works out how fast a speaker is moving from where their voice comes from over time.
     * Positions arrive 50 times a second but only change 20 times a second, so the speed is
     * measured over at least a tenth of a second and smoothed.
     */
    public static final class Tracker {
        private static final long MEASURE_NANOS = 100_000_000L, SILENCE_NANOS = 500_000_000L;
        private double fromX, fromY, fromZ;
        private long fromNanos, lastNanos;
        private boolean started;
        private final double[] velocity = new double[3];

        /** Call with each position as it arrives. Returns the speed in blocks per second. */
        public double[] update(double x, double y, double z, long nanos) {
            if (!started || nanos - lastNanos > SILENCE_NANOS) {
                // First word, or they stopped talking for a while: start measuring afresh.
                started = true;
                fromX = x;
                fromY = y;
                fromZ = z;
                fromNanos = nanos;
                velocity[0] = velocity[1] = velocity[2] = 0;
            } else if (nanos - fromNanos >= MEASURE_NANOS) {
                double seconds = (nanos - fromNanos) / 1e9;
                double vx = (x - fromX) / seconds, vy = (y - fromY) / seconds, vz = (z - fromZ) / seconds;
                if (vx * vx + vy * vy + vz * vz > MAX_SPEED * MAX_SPEED) {
                    velocity[0] = velocity[1] = velocity[2] = 0;
                } else {
                    velocity[0] = velocity[0] * 0.5 + vx * 0.5;
                    velocity[1] = velocity[1] * 0.5 + vy * 0.5;
                    velocity[2] = velocity[2] * 0.5 + vz * 0.5;
                }
                fromX = x;
                fromY = y;
                fromZ = z;
                fromNanos = nanos;
            }
            lastNanos = nanos;
            return velocity;
        }
    }

    private static double clamp(double v, double low, double high) {
        return Math.max(low, Math.min(high, v));
    }
}
