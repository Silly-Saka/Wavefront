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
*///?}
//? if neoforge && <1.20.5 {
/*import net.neoforged.fml.loading.FMLEnvironment;
*///?}
//? if forge {
/*import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;
*///?}
//? if forge && >=1.21 {
/*import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
*///?}

// The mod's starting point. Fabric, NeoForge and Forge each have their own way of calling it,
// and NeoForge and Forge both changed theirs once along the way.
//
// It now starts on a server too, where it only adds the /wavefront command and the messages a
// server running Wavefront sends its players (see wavefront.server.WavefrontServer). Everything
// to do with sound, settings screens and the player's game is client-only and is never touched
// on a server.
//? if neoforge || forge {
/*@Mod("wavefront")
*///?} else {
@Entrypoint
//?}
public class WavefrontMod /*? if fabric {*/ implements ModInitializer /*?}*/ {
    public static final String MOD_ID = "wavefront";
    public static final Logger DEBUG_LOGGER = LoggerFactory.getLogger(MOD_ID);
    /** False on a dedicated server, where there is no player, no sound and no settings screen. */
    public static volatile boolean CLIENT = true;

    //? if fabric {
    @Override
    public void onInitialize() {
        net.fabricmc.loader.api.FabricLoader loader = net.fabricmc.loader.api.FabricLoader.getInstance();
        wavefront.server.WavefrontServer.init(loader.getConfigDir());
        net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback.EVENT.register(
                (dispatcher, access, environment) -> wavefront.server.WavefrontServer.commands(dispatcher));
        net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.JOIN.register(
                (handler, sender, server) -> wavefront.server.WavefrontServer.joined(handler.getPlayer()));
        if (loader.getEnvironmentType() != net.fabricmc.api.EnvType.CLIENT) {
            CLIENT = false;
            return;
        }
        Config.CONFIG.load();
        Config.refreshEffective();
    }
    //?}

    //? if neoforge && >=1.20.5 {
    /*public WavefrontMod(ModContainer container, Dist dist) {
        wavefront.server.WavefrontServer.init(net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get());
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.RegisterCommandsEvent e)
                -> wavefront.server.WavefrontServer.commands(e.getDispatcher()));
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent e) -> {
            if (e.getEntity() instanceof net.minecraft.server.level.ServerPlayer p) wavefront.server.WavefrontServer.joined(p);
        });
        if (!dist.isClient()) {
            CLIENT = false;
            return;
        }
        WavefrontClientSetup.init(container);
    }
    *///?}

    //? if neoforge && <1.20.5 {
    /*public WavefrontMod() {
        wavefront.server.WavefrontServer.init(net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get());
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.RegisterCommandsEvent e)
                -> wavefront.server.WavefrontServer.commands(e.getDispatcher()));
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent e) -> {
            if (e.getEntity() instanceof net.minecraft.server.level.ServerPlayer p) wavefront.server.WavefrontServer.joined(p);
        });
        if (FMLEnvironment.dist != Dist.CLIENT) {
            CLIENT = false;
            return;
        }
        WavefrontClientSetup.init();
    }
    *///?}

    //? if forge && >=1.21 {
    /*public WavefrontMod(FMLJavaModLoadingContext context) {
        serverSide();
        if (FMLEnvironment.dist != Dist.CLIENT) {
            CLIENT = false;
            return;
        }
        WavefrontClientSetup.init(context);
    }
    *///?}

    //? if forge && <1.21 {
    /*// Newer builds of Forge for these versions warn that this way of starting a mod is on its
    // way out, in favour of the way used above for 1.21. It is kept on purpose: the older way
    // is the only one that also works on the earlier Forge builds many modpacks still use, and
    // it still works on the newest. Hence no warning asked for here.
    @SuppressWarnings("removal")
    public WavefrontMod() {
        serverSide();
        if (FMLEnvironment.dist != Dist.CLIENT) {
            CLIENT = false;
            return;
        }
        WavefrontClientSetup.init();
    }
    *///?}

    // Forge changed how a mod listens for events in 1.21.6.
    //? if forge && >=1.21.6 {
    /*private static void serverSide() {
        wavefront.server.WavefrontServer.init(net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get());
        net.minecraftforge.event.RegisterCommandsEvent.BUS.addListener(e -> wavefront.server.WavefrontServer.commands(e.getDispatcher()));
        net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent.BUS.addListener(e -> {
            if (e.getEntity() instanceof net.minecraft.server.level.ServerPlayer p) wavefront.server.WavefrontServer.joined(p);
        });
    }
    *///?}

    //? if forge && <1.21.6 {
    /*private static void serverSide() {
        wavefront.server.WavefrontServer.init(net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get());
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.RegisterCommandsEvent e)
                -> wavefront.server.WavefrontServer.commands(e.getDispatcher()));
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent e) -> {
            if (e.getEntity() instanceof net.minecraft.server.level.ServerPlayer p) wavefront.server.WavefrontServer.joined(p);
        });
    }
    *///?}
}
