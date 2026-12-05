package wavefront.mc;

import net.minecraft.core.registries.Registries;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;

import java.nio.file.Path;

/**
 * The parts of {@link Platform} a dedicated server needs too (the server works out sounds for
 * players when it is asked to). Kept apart because Platform also touches the player's game,
 * which a server does not have, and a class that names such things can fail to load there.
 */
public final class Common {
    private Common() {}

    /** The folder where mods keep their settings files. */
    public static Path configDir() {
        //? if fabric {
        return net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir();
        //?} else if neoforge {
        /*return net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get();
        *///?} else {
        /*return net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get();
        *///?}
    }

    /** The time of day in ticks: 0 is 6 in the morning, 6000 noon, 18000 midnight. */
    public static long dayTime(net.minecraft.world.level.Level level) {
        //? if >=26.1 {
        return level.getDefaultClockTime();
        //?} else {
        /*return level.getDayTime();
        *///?}
    }

    /** The block tag with this name, such as "minecraft:planks", or null if the name is not a valid one. */
    public static TagKey<Block> blockTag(String name) {
        //? if >=1.21.11 {
        net.minecraft.resources.Identifier id = net.minecraft.resources.Identifier.tryParse(name);
        //?} else {
        /*net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.tryParse(name);
        *///?}
        return id == null ? null : TagKey.create(Registries.BLOCK, id);
    }

}
