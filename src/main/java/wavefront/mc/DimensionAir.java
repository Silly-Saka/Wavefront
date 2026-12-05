package wavefront.mc;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.redsmods.wavefront.WavefrontMod;
import net.minecraft.world.level.Level;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Air given outright for a dimension, from {@code config/wavefront/dimension_air.json}, in place
 * of the air worked out from its biomes. For dimensions from other mods whose air is nothing like
 * the game's: a planet with a thin, cold atmosphere, or no air at all.
 *
 * Each entry is the dimension's name and either {@code "none"} (no air: only sound carried through
 * solid blocks is heard) or an object with {@code celsius}, {@code humidity} (percent) and,
 * optionally, {@code speed} (metres per second, for a gas that is not air).
 *
 * The vanilla dimensions need nothing here: the Nether's biomes make its air hot and dry, the
 * End's mild.
 */
public final class DimensionAir {
    private DimensionAir() {}

    private static final String FILE = "wavefront/dimension_air.json";

    /** One dimension's air: null celsius means no air. */
    public record Air(boolean vacuum, double celsius, double humidity, double speed) {}

    private static volatile Map<String, Air> known;

    /** The air given for this level's dimension, or null to work it out from the biomes. */
    public static Air of(Level level) {
        Map<String, Air> map = known;
        if (map == null) map = load();
        return map.get(name(level));
    }

    /** Reads the file again, after it has been edited. */
    public static void reload() {
        known = null;
    }

    /** The dimension's name, such as "minecraft:the_nether". */
    public static String name(Level level) {
        // The key prints as "ResourceKey[minecraft:dimension / minecraft:the_nether]" in every version.
        String key = String.valueOf(level.dimension());
        int slash = key.lastIndexOf(" / ");
        int end = key.lastIndexOf(']');
        return slash >= 0 && end > slash ? key.substring(slash + 3, end).trim() : key;
    }

    private static synchronized Map<String, Air> load() {
        if (known != null) return known;
        Map<String, Air> map = new HashMap<>();
        Path file = Platform.configDir().resolve(FILE);
        try {
            if (!Files.isRegularFile(file)) writeExample(file);
            try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                JsonObject root = JsonParser.parseReader(r).getAsJsonObject();
                JsonObject dims = root.has("dimensions") ? root.getAsJsonObject("dimensions") : new JsonObject();
                for (Map.Entry<String, JsonElement> e : dims.entrySet()) {
                    JsonElement v = e.getValue();
                    if (v.isJsonPrimitive() && "none".equalsIgnoreCase(v.getAsString())) {
                        map.put(e.getKey(), new Air(true, 0, 0, 0));
                    } else if (v.isJsonObject()) {
                        JsonObject o = v.getAsJsonObject();
                        double c = o.has("celsius") ? o.get("celsius").getAsDouble() : 20.0;
                        double h = o.has("humidity") ? o.get("humidity").getAsDouble() : 50.0;
                        double s = o.has("speed") ? o.get("speed").getAsDouble() : 0.0;
                        map.put(e.getKey(), new Air(false, c, h, s));
                    }
                }
            }
        } catch (Exception e) {
            WavefrontMod.DEBUG_LOGGER.warn("Wavefront: could not read {}; every dimension's air comes from its biomes", file, e);
        }
        known = map;
        return map;
    }

    private static void writeExample(Path file) throws Exception {
        Files.createDirectories(file.getParent());
        try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            w.write("""
                    {
                      "_comment": [
                        "Air for dimensions from other mods, used in place of the air Wavefront works out from the biomes.",
                        "Give the dimension's name, then either \\"none\\" (no air: only sound carried through solid blocks is heard,",
                        "everywhere in that dimension, even inside a sealed base) or its air: celsius, humidity (percent) and,",
                        "if it is not air, the speed of sound in metres per second. Temperatures are kept between -20 and 50.",
                        "The examples below are not real dimension names; rename them to use them. The game's own dimensions need nothing here.",
                        "Changes are read when you next join a world."
                      ],
                      "dimensions": {
                        "examplemod:the_moon": "none",
                        "examplemod:mars": { "celsius": -20, "humidity": 0, "speed": 240 }
                      }
                    }
                    """);
        }
    }
}
