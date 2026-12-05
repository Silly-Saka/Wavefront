package wavefront.mc;

import com.redsmods.wavefront.config.Config;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import wavefront.acoustics.AcousticDatabase;
import wavefront.acoustics.AcousticMaterial;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What sound actually meets at a surface, which is not always the block itself:
 * <ul>
 *   <li>Covered: a thin layer on top of a floor (a layer of snow, a carpet, moss) is what a sound
 *       bouncing off the floor meets, even though it is too thin for the game to count as solid.
 *       Fresh snow is one of the best sound soakers in nature, which is why a snowy forest is so
 *       hushed: even one layer of it makes the ground soak up most of the middle and top of a
 *       sound.</li>
 *   <li>Soaked: earth, sand, gravel, moss, snow, wool and the like left out in the rain fill up
 *       with water, and water does not soak up sound. A soaked surface soaks up about half as
 *       much as a dry one, so after rain outdoor echoes come back stronger.</li>
 *   <li>Frozen: in a biome cold enough for snow, earth, mud, sand and gravel are frozen hard and
 *       reflect more, part of the way to ice.</li>
 * </ul>
 * Works for blocks from other mods too, by the material the database gives them.
 */
public final class Weathering {
    private Weathering() {}

    /** How far a soaked surface goes towards water. */
    public static final double SOAKED = 0.5;
    /** How far frozen ground goes towards ice. */
    public static final double FROZEN = 0.4;

    /** Materials that take up rain water. */
    private static final Set<String> SOAKS = Set.of("packed_earth", "sand", "gravel", "moss", "snow", "powder_snow", "wool", "carpet", "hay", "mud");
    /** Materials that freeze hard. */
    private static final Set<String> FREEZES = Set.of("packed_earth", "mud", "sand", "gravel");
    /** Materials that, lying thin on a floor, are what a sound meets instead of the floor. */
    private static final Set<String> COVERS = Set.of("snow", "powder_snow", "carpet", "moss", "wool");

    private static final Map<String, AcousticMaterial> MADE = new ConcurrentHashMap<>();

    /**
     * The material sound meets on the {@code face} side of the block at {@code pos}: the block's
     * own, or what covers it, soaked or frozen as the weather has it.
     */
    public static AcousticMaterial surface(AcousticDatabase db, Level level, BlockPos pos, Direction face) {
        BlockState state = level.getBlockState(pos);
        AcousticMaterial material = AcousticSolver.info(db, state).material;
        if (!Config.getInstance().weathering) return material;
        try {
            BlockPos front = pos.relative(face);
            if (face == Direction.UP) {
                BlockState above = level.getBlockState(front);
                if (!above.isAir() && above.getFluidState().isEmpty()) {
                    AcousticMaterial cover = AcousticSolver.info(db, above).material;
                    if (cover != null && COVERS.contains(cover.name)) material = cover;
                }
            }
            if (material == null) return null;
            if (SOAKS.contains(material.name) && level.isRainingAt(front)) {
                return changed(db, material, "water", SOAKED, "soaked ");
            }
            if (FREEZES.contains(material.name) && frozen(level, pos)) {
                return changed(db, material, "ice", FROZEN, "frozen ");
            }
        } catch (Throwable ignored) {
            // the block as it is
        }
        return material;
    }

    /** As {@link #surface}, for code that only has the middle absorption to go on (the bass simulation). */
    public static double middleAbsorption(AcousticDatabase db, Level level, BlockPos pos, Direction face) {
        AcousticMaterial m = surface(db, level, pos, face);
        return m == null ? 0.0 : m.middleAbsorption();
    }

    private static boolean frozen(Level level, BlockPos pos) {
        Biome biome = level.getBiome(pos).value();
        double temperature = biome.getBaseTemperature();
        int above = pos.getY() - (level.getSeaLevel() + 17);
        if (above > 0) temperature -= above * 0.05 / 40.0;
        return temperature < wavefront.acoustics.Climate.SNOW_LINE;
    }

    private static AcousticMaterial changed(AcousticDatabase db, AcousticMaterial material, String toward, double share, String prefix) {
        String name = prefix + material.name;
        AcousticMaterial known = MADE.get(name);
        if (known != null && known.realLoss1m == material.realLoss1m) return known;
        AcousticMaterial other = db.material(toward);
        if (other == null) return material;
        AcousticMaterial made = material.surfaceToward(other, share, name);
        MADE.put(name, made);
        return made;
    }

    /** Forgets what it made, when the database is loaded again. */
    public static void clear() {
        MADE.clear();
    }
}
