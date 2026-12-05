package wavefront.acoustics;

/**
 * Turns a Minecraft biome's climate into real air: a temperature in C and a relative humidity.
 *
 * It works from the two numbers every biome has, from the game or from any mod:
 * <ul>
 *   <li>temperature: from -0.7 (frozen peaks) to 2.0 (desert, savanna, badlands, the Nether).
 *       Below 0.15 the game makes it snow instead of rain, so 0.15 is taken as freezing.</li>
 *   <li>downfall: from 0 (desert) through 0.4 (plains) and 0.8 (forest) to 1 (mushroom fields).
 *       The game only colours grass and leaves with it; here it stands for how humid the air is.</li>
 * </ul>
 * The game's numbers are not real units, so the scale is a choice, made so that ordinary biomes
 * get ordinary air: plains about 19 C and 49 %, forest 16 C and 73 %, jungle 24 C and 79 %, desert
 * 35 C and 25 %, snowy plains -4 C. The game's own temperature also falls with height above sea
 * level, so mountain tops come out colder without anything further here.
 *
 * The biome's numbers are taken as the air on a clear afternoon. Through the night the air cools
 * (dry air more) while the water in it stays the same, so its humidity rises, often to 100 % by
 * dawn in damp biomes, as it does in real life. Rain or snow brings the humidity to about 95 %
 * (measured during rain: mostly 90 to 100 %) and cools the air a little. Underground the air is
 * cave air: as warm as the day's average and damp.
 */
public final class Climate {
    private Climate() {}

    /** The game's temperature below which it snows: taken as 0 C. */
    public static final double SNOW_LINE = 0.15;
    /** How many C one unit of game temperature is (0.15 to 1.0 spans 0 to 25 C). */
    public static final double C_PER_UNIT = 25.0 / 0.85;
    /** No biome is hotter than this; the game's hottest biomes are all 2.0, which would be 54 C. */
    public static final double HOTTEST = 35.0;
    /** Humidity on a clear afternoon, at downfall 0 and 1. */
    public static final double DRIEST = 25.0, DAMPEST = 85.0;
    /** How much the air cools by the end of the night, in dry and in damp biomes. */
    public static final double NIGHT_DRY = 12.0, NIGHT_DAMP = 6.0;
    /** The humidity while it rains or snows, and how much the rain cools the air. */
    public static final double RAIN_HUMIDITY = 95.0, RAIN_COOLING = 3.0;
    /** The humidity of cave air. */
    public static final double CAVE_HUMIDITY = 95.0;

    /** The air temperature in C for the game's temperature. */
    public static double celsius(double gameTemperature) {
        double c = (gameTemperature - SNOW_LINE) * C_PER_UNIT;
        return Math.max(Atmosphere.COLDEST, Math.min(HOTTEST, c));
    }

    /** The relative humidity on a clear afternoon, in percent, for the game's downfall. */
    public static double humidity(double downfall) {
        return DRIEST + (DAMPEST - DRIEST) * Math.max(0.0, Math.min(1.0, downfall));
    }

    /** How much the air cools from afternoon to dawn: more in dry air, as in a desert. */
    public static double nightCooling(double downfall) {
        double damp = Math.max(0.0, Math.min(1.0, downfall / 0.4));
        return NIGHT_DRY + (NIGHT_DAMP - NIGHT_DRY) * damp;
    }

    /**
     * How warm the time of day is: 1 at the warmest (mid-afternoon), 0 at the coldest (before
     * dawn). Minecraft's day starts at 6 in the morning (time 0), noon is 6000.
     */
    public static double warmth(long dayTime) {
        double t = Math.floorMod(dayTime, 24000L);
        return 0.5 + 0.5 * Math.cos(2.0 * Math.PI * (t - 8000.0) / 24000.0);
    }

    /** Water vapour pressure in hPa at saturation (Magnus formula). */
    static double saturation(double celsius) {
        return 6.112 * Math.exp(17.62 * celsius / (243.12 + celsius));
    }

    /**
     * The air: {temperature in C, relative humidity in percent}.
     *
     * @param gameTemperature the biome's temperature where the listener is (with height)
     * @param downfall        the biome's downfall
     * @param warmth          how warm the time of day is, 0 to 1 (see {@link #warmth(long)})
     * @param wet             how hard it is raining or snowing there, 0 to 1
     * @param underground     no sky anywhere above: cave air
     */
    public static double[] air(double gameTemperature, double downfall, double warmth, double wet, boolean underground) {
        double afternoon = celsius(gameTemperature);
        double cooling = nightCooling(downfall);
        if (underground) {
            return new double[]{Math.max(Atmosphere.COLDEST, afternoon - cooling / 2.0), CAVE_HUMIDITY};
        }
        double vapour = saturation(afternoon) * humidity(downfall) / 100.0;
        double celsius = afternoon - cooling * (1.0 - Math.max(0.0, Math.min(1.0, warmth)));
        double humidity = Math.min(100.0, 100.0 * vapour / saturation(celsius));
        double w = Math.max(0.0, Math.min(1.0, wet));
        celsius -= RAIN_COOLING * w;
        humidity += (Math.max(humidity, RAIN_HUMIDITY) - humidity) * w;
        return new double[]{Math.max(Atmosphere.COLDEST, celsius), humidity};
    }
}
