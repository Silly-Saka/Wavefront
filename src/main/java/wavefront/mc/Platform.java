package wavefront.mc;

import java.nio.file.Path;

/** The few things that differ between mod loaders. */
public final class Platform {
    private Platform() {}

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
}
