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

// The mod's starting point. Fabric and NeoForge each have their own way of calling it.
//? if neoforge {
/*@Mod(value = "wavefront", dist = Dist.CLIENT)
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
}
