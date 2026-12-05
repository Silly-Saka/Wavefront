package wavefront.acoustics;

/**
 * The air sound is travelling through: its temperature and humidity, and what follows from them,
 * how fast sound moves and how quickly the air soaks up high notes.
 *
 * Starts as standard air (20 C, 50 % humidity, 343 m/s) until the game says otherwise. The
 * values are kept together and swapped all at once, so a sound being worked out on another thread
 * never sees the speed of one air and the absorption of another.
 */
public final class Atmosphere {
    private Atmosphere() {}

    public static final double STANDARD_CELSIUS = 20.0, STANDARD_HUMIDITY = 50.0;
    /** The ISO 9613-1 formula holds from -20 C to +50 C; the air is kept inside that. */
    public static final double COLDEST = -20.0, HOTTEST = 50.0;

    /** One set of air conditions and what follows from them. */
    public static final class Air {
        public final double celsius, humidity, speed;
        final double[] dbPerMetre;

        Air(double celsius, double humidity, double speed, double[] dbPerMetre) {
            this.celsius = celsius;
            this.humidity = humidity;
            this.speed = speed;
            this.dbPerMetre = dbPerMetre;
        }
    }

    private static volatile Air now = standard();

    private static Air standard() {
        return new Air(STANDARD_CELSIUS, STANDARD_HUMIDITY, Bands.SPEED_OF_SOUND, AirAbsorption.DB_PER_METRE.clone());
    }

    /** The air as it is now. */
    public static Air now() {
        return now;
    }

    /** How fast sound travels through the air now, in blocks (metres) per second. */
    public static double speed() {
        return now.speed;
    }

    /** Sets the air. Temperature in C, relative humidity in percent. */
    public static void set(double celsius, double humidity) {
        double c = Math.max(COLDEST, Math.min(HOTTEST, celsius));
        double h = Math.max(0.0, Math.min(100.0, humidity));
        double[] table = new double[Bands.COUNT];
        for (int b = 0; b < Bands.COUNT; b++) table[b] = AirAbsorption.dbPerMetre(Bands.HZ[b], c, h);
        now = new Air(c, h, speedAt(c), table);
    }

    /** Back to standard air. */
    public static void reset() {
        now = standard();
    }

    /**
     * Speed of sound in dry air: 331.3 m/s at 0 C, rising with the square root of the absolute
     * temperature (343.2 at 20 C, 355.4 at 40 C, 318.8 at -20 C). Humidity speeds it up by under
     * half a percent even in hot, saturated air, too little to hear, so it is left out.
     */
    public static double speedAt(double celsius) {
        return 331.3 * Math.sqrt(1.0 + celsius / 273.15);
    }
}
