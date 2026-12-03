package com.redsmods.wavefront;

import com.redsmods.wavefront.config.Config;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

//? if fabric {
import dev.kikugie.fletching_table.annotation.fabric.Entrypoint;
import net.fabricmc.api.ModInitializer;
//?}
//? if neoforge {
/*import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
*///?}
//? if forge {
/*import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
*///?}

// The mod's starting point. Fabric, NeoForge and Forge each have their own way of calling it.
//? if neoforge {
/*@Mod(value = "wavefront", dist = Dist.CLIENT)
*///?} else if forge {
/*@Mod("wavefront")
*///?} else {
@Entrypoint
//?}
public class WavefrontMod /*? if fabric {*/ implements ModInitializer /*?}*/ {
    public static final String MOD_ID = "wavefront";
    public static final Logger DEBUG_LOGGER = LoggerFactory.getLogger(MOD_ID);

    //? if fabric {
    @Override
    public void onInitialize() {
        Config.CONFIG.load();
        Config.refreshEffective();
    }
    //?}

    //? if neoforge {
    /*public WavefrontMod(ModContainer container) {
        Config.CONFIG.load();
        Config.refreshEffective();
        // NeoForge has no Mod Menu: this puts a Config button on the mod in its own mod list.
        container.registerExtensionPoint(IConfigScreenFactory.class, (mod, parent) -> new wavefront.mc.ui.WavefrontScreen(parent));
    }
    *///?}

    //? if forge {
    /*public WavefrontMod(FMLJavaModLoadingContext context) {
        // Forge would start this on a server with no player and no sound, too. Nothing to do there.
        if (FMLEnvironment.dist != Dist.CLIENT) return;
        Config.CONFIG.load();
        Config.refreshEffective();
        // Forge has no Mod Menu: this puts a Config button on the mod in its own mod list.
        context.registerExtensionPoint(ConfigScreenHandler.ConfigScreenFactory.class,
                () -> new ConfigScreenHandler.ConfigScreenFactory((client, parent) -> new wavefront.mc.ui.WavefrontScreen(parent)));
    }
    *///?}
}
