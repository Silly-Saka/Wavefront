package wavefront.mc;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import wavefront.acoustics.Atmosphere;
import wavefront.acoustics.Climate;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Sets the air sound travels through from where the listener is: the biome's temperature and
 * downfall, the height, the weather, the time of day, and whether there is sky overhead at all
 * (see {@link Climate} for how those become a temperature and a humidity). Works for biomes from
 * other mods as well, since it only uses the numbers every biome carries.
 *
 * Looked at once a second. The air changes gradually, over several seconds, so walking over a
 * biome border or the rain starting never makes sounds jump.
 */
public final class LocalAir {
    private LocalAir() {}

    /** How far the air moves towards what it should be at each look (once a second). */
    private static final double GLIDE = 0.2;

    private static int ticks;
    private static boolean known;
    private static Level lastLevel;
    private static double celsius = Atmosphere.STANDARD_CELSIUS, humidity = Atmosphere.STANDARD_HUMIDITY;

    /** Once a game tick, on the game's thread. */
    public static void tick(Level level, Player player, boolean on) {
        if (level == null || player == null) {
            if (known) {
                Atmosphere.reset();
                known = false;
            }
            return;
        }
        if (level != lastLevel) {
            lastLevel = level;
            known = false; // a new world or dimension: take its air at once
            DimensionAir.reload();
        }
        if (known && ++ticks < 20) return;
        ticks = 0;
        // Air given outright for this dimension (dimension_air.json) holds whatever the setting.
        DimensionAir.Air given = DimensionAir.of(level);
        if (given != null) {
            if (given.vacuum()) Atmosphere.setVacuum();
            else Atmosphere.set(given.celsius(), given.humidity(), given.speed());
            known = true;
            return;
        }
        if (!on) {
            Atmosphere.reset(); // standard air, looked at again in a second
            celsius = Atmosphere.STANDARD_CELSIUS;
            humidity = Atmosphere.STANDARD_HUMIDITY;
            known = true;
            return;
        }
        try {
            BlockPos pos = BlockPos.containing(player.getEyePosition());
            Biome biome = level.getBiome(pos).value();
            // The game's own temperature falls with height from a little above sea level.
            double temperature = biome.getBaseTemperature();
            int above = pos.getY() - (level.getSeaLevel() + 17);
            if (above > 0) temperature -= above * 0.05 / 40.0;
            boolean sky = level.dimensionType().hasSkyLight();
            boolean underground = sky && level.getBrightness(LightLayer.SKY, pos) == 0;
            double warmth = sky && !level.dimensionType().hasFixedTime() ? Climate.warmth(Platform.dayTime(level)) : 1.0;
            double wet = biome.hasPrecipitation() ? level.getRainLevel(1f) : 0.0;
            double[] air = Climate.air(temperature, downfall(biome), warmth, wet, underground);
            if (!known) {
                celsius = air[0];
                humidity = air[1];
                known = true;
            } else {
                celsius += (air[0] - celsius) * GLIDE;
                humidity += (air[1] - humidity) * GLIDE;
            }
            Atmosphere.set(celsius, humidity);
        } catch (Throwable t) {
            // standard air
        }
    }

    /** What Show Timings says about the air. */
    public static String describe() {
        Atmosphere.Air air = Atmosphere.now();
        if (air.vacuum) return "no air";
        return String.format("air %.0f C %.0f%%", air.celsius, air.humidity);
    }

    private static final Map<Biome, Float> DOWNFALL = Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * A biome's downfall. The game keeps it in the biome's climate, a record it does not hand out,
     * so it is read by its shape (a flag, a temperature, a kind and the downfall), which is the same
     * in every version whatever the names. 0.5 (between plains and forest) if it cannot be read.
     */
    static double downfall(Biome biome) {
        Float known = DOWNFALL.get(biome);
        if (known != null) return known;
        float downfall = 0.5f;
        try {
            for (Field field : Biome.class.getDeclaredFields()) {
                Class<?> type = field.getType();
                if (!type.isRecord()) continue;
                RecordComponent[] parts = type.getRecordComponents();
                if (parts.length != 4 || parts[0].getType() != boolean.class
                        || parts[1].getType() != float.class || parts[3].getType() != float.class) continue;
                field.setAccessible(true);
                Object climate = field.get(biome);
                Method read = parts[3].getAccessor();
                read.setAccessible(true);
                downfall = (Float) read.invoke(climate);
                break;
            }
        } catch (Throwable ignored) {
            // the middle value
        }
        DOWNFALL.put(biome, downfall);
        return downfall;
    }
}
