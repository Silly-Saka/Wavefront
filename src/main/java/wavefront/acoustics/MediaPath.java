package wavefront.acoustics;

/**
 * Follows a sound along its path through air, water and lava, one short step at a time, and
 * adds up what that does to it: how long the trip takes, and how much is lost each time the
 * path crosses from one medium into another.
 */
public final class MediaPath {
    private Medium current;
    private double seconds, length, airLength, crossingLossDb, pending;
    private int crossings;
    /** How steeply the stretch being followed runs (cosine of its angle from straight up or down), when slant counts. */
    private double steepness = 1.0;
    private boolean slant;

    /**
     * Says which way the next stretches run. With {@code slant} on, a crossing of a water or lava
     * surface costs more the shallower the path meets it (see {@link Medium#crossingLossDb(Medium, Medium, double)}).
     * Surfaces are taken as level, as fluid surfaces in the game are.
     */
    public void heading(double dx, double dy, double dz, boolean slant) {
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        this.steepness = length < 1e-9 ? 1.0 : Math.abs(dy) / length;
        this.slant = slant;
    }

    /**
     * The next stretch of the path: {@code metres} long, all inside {@code medium}.
     *
     * A null medium means a solid block. Solids are dealt with as walls elsewhere, so here the
     * stretch simply counts as more of whatever came before it. That way a note block sitting
     * under water starts in water, and a stone wall between two pools is not mistaken for air.
     * A path that begins inside a solid takes on the first real medium it meets.
     */
    public void step(Medium medium, double metres) {
        if (metres <= 0) return;
        if (medium == null) {
            if (current == null) pending += metres;
            else step(current, metres);
            return;
        }
        if (pending > 0) {
            double start = pending;
            pending = 0;
            current = medium;
            step(medium, start);
        }
        if (current != null && medium != current) {
            crossingLossDb += slant ? Medium.crossingLossDb(current, medium, steepness) : Medium.crossingLossDb(current, medium);
            crossings++;
        }
        current = medium;
        seconds += metres / (medium == Medium.AIR ? Atmosphere.speed() : medium.speed);
        length += metres;
        if (medium == Medium.AIR) airLength += metres;
    }

    /** Travel time for the whole path. A path that never left solid blocks is timed as air. */
    public double seconds() {
        return seconds + pending / Atmosphere.speed();
    }

    public double length() {
        return length + pending;
    }

    /** How much of the path is in air, which is the only part air absorption acts on. */
    public double airLength() {
        return airLength + pending;
    }

    /** Total loss in dB from every boundary crossed. */
    public double crossingLossDb() {
        return crossingLossDb;
    }

    public int crossings() {
        return crossings;
    }

    /** The medium at the end of the path so far, or null if nothing has been added. */
    public Medium last() {
        return current;
    }
}
