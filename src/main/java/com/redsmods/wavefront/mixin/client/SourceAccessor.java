package com.redsmods.wavefront.mixin.client;

import com.mojang.blaze3d.audio.Channel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

//? if fabric {
@dev.kikugie.fletching_table.annotation.MixinEnvironment(type = dev.kikugie.fletching_table.annotation.MixinEnvironment.Env.CLIENT)
//?}
@Mixin(Channel.class)
public interface SourceAccessor {
    /**
     * Accessor for the private `sources` map in SourceManager,
     * which maps SoundInstance → Channel.
     */
    @Accessor("source")
    int getSource();
}