package com.redsmods.wavefront;

import com.redsmods.wavefront.config.Config;

/**
 * The client-only part of starting the mod on NeoForge and Forge: loading the settings and
 * putting a Config button on the mod in the loader's own mod list. Kept apart from WavefrontMod
 * so that a dedicated server, which starts WavefrontMod too, never loads a class that exists
 * only in the player's game. (On Fabric, Mod Menu finds the settings screen by itself.)
 */
public final class WavefrontClientSetup {
    private WavefrontClientSetup() {}

    //? if neoforge && >=1.20.5 {
    /*public static void init(net.neoforged.fml.ModContainer container) {
        Config.CONFIG.load();
        Config.refreshEffective();
        // NeoForge has no Mod Menu: this puts a Config button on the mod in its own mod list.
        container.registerExtensionPoint(net.neoforged.neoforge.client.gui.IConfigScreenFactory.class,
                (mod, parent) -> new wavefront.mc.ui.WavefrontScreen(parent));
    }
    *///?}

    //? if neoforge && <1.20.5 {
    /*public static void init() {
        Config.CONFIG.load();
        Config.refreshEffective();
        net.neoforged.fml.ModLoadingContext.get().registerExtensionPoint(net.neoforged.neoforge.client.ConfigScreenHandler.ConfigScreenFactory.class,
                () -> new net.neoforged.neoforge.client.ConfigScreenHandler.ConfigScreenFactory((client, parent) -> new wavefront.mc.ui.WavefrontScreen(parent)));
    }
    *///?}

    //? if forge && >=1.21 {
    /*public static void init(net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext context) {
        Config.CONFIG.load();
        Config.refreshEffective();
        context.registerExtensionPoint(net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory.class,
                () -> new net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory((client, parent) -> new wavefront.mc.ui.WavefrontScreen(parent)));
    }
    *///?}

    //? if forge && <1.21 {
    /*@SuppressWarnings("removal")
    public static void init() {
        Config.CONFIG.load();
        Config.refreshEffective();
        net.minecraftforge.fml.ModLoadingContext.get().registerExtensionPoint(net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory.class,
                () -> new net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory((client, parent) -> new wavefront.mc.ui.WavefrontScreen(parent)));
    }
    *///?}
}
