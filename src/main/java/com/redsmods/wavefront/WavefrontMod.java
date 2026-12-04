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
import net.neoforged.fml.common.Mod;
*///?}
//? if neoforge && >=1.20.5 {
/*import net.neoforged.fml.ModContainer;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
*///?}
//? if neoforge && <1.20.5 {
/*import net.neoforged.fml.ModLoadingContext;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.client.ConfigScreenHandler;
*///?}
//? if forge {
/*import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;
*///?}
//? if forge && >=1.21 {
/*import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
*///?}
//? if forge && <1.21 {
/*import net.minecraftforge.fml.ModLoadingContext;
*///?}

// The mod's starting point. Fabric, NeoForge and Forge each have their own way of calling it,
// and NeoForge and Forge both changed theirs once along the way.
//? if neoforge && >=1.20.5 {
/*@Mod(value = "wavefront", dist = Dist.CLIENT)
*///?} else if neoforge || forge {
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

    //? if neoforge && >=1.20.5 {
    /*public WavefrontMod(ModContainer container) {
        Config.CONFIG.load();
        Config.refreshEffective();
        // NeoForge has no Mod Menu: this puts a Config button on the mod in its own mod list.
        container.registerExtensionPoint(IConfigScreenFactory.class, (mod, parent) -> new wavefront.mc.ui.WavefrontScreen(parent));
    }
    *///?}

    //? if neoforge && <1.20.5 {
    /*public WavefrontMod() {
        // Older NeoForge would start this on a server with no player and no sound, too. Nothing to do there.
        if (FMLEnvironment.dist != Dist.CLIENT) return;
        Config.CONFIG.load();
        Config.refreshEffective();
        // NeoForge has no Mod Menu: this puts a Config button on the mod in its own mod list.
        ModLoadingContext.get().registerExtensionPoint(ConfigScreenHandler.ConfigScreenFactory.class,
                () -> new ConfigScreenHandler.ConfigScreenFactory((client, parent) -> new wavefront.mc.ui.WavefrontScreen(parent)));
    }
    *///?}

    //? if forge && >=1.21 {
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

    //? if forge && <1.21 {
    /*// Newer builds of Forge for these versions warn that this way of starting a mod is on its
    // way out, in favour of the way used above for 1.21. It is kept on purpose: the older way
    // is the only one that also works on the earlier Forge builds many modpacks still use, and
    // it still works on the newest. Hence no warning asked for here.
    @SuppressWarnings("removal")
    public WavefrontMod() {
        // Forge would start this on a server with no player and no sound, too. Nothing to do there.
        if (FMLEnvironment.dist != Dist.CLIENT) return;
        Config.CONFIG.load();
        Config.refreshEffective();
        // Forge has no Mod Menu: this puts a Config button on the mod in its own mod list.
        ModLoadingContext.get().registerExtensionPoint(ConfigScreenHandler.ConfigScreenFactory.class,
                () -> new ConfigScreenHandler.ConfigScreenFactory((client, parent) -> new wavefront.mc.ui.WavefrontScreen(parent)));
    }
    *///?}
}
