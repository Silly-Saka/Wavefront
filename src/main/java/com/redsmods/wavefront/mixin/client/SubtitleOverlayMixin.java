package com.redsmods.wavefront.mixin.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.SubtitleOverlay;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEventListener;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import wavefront.mc.Subtitles;

/**
 * Wavefront: lets the game's own subtitle box follow what the mod did to each sound (see
 * {@link Subtitles}). Both hooks are optional ("require = 0"): if another mod has rebuilt the
 * subtitle box so that they no longer fit, they are left out and the subtitles stay as that mod
 * made them.
 */
//? if fabric {
@dev.kikugie.fletching_table.annotation.MixinEnvironment(type = dev.kikugie.fletching_table.annotation.MixinEnvironment.Env.CLIENT)
//?}
@Mixin(SubtitleOverlay.class)
public abstract class SubtitleOverlayMixin {
    // When a subtitle is about to be added: it may be held back, changed or dropped. From
    // Minecraft 1.20.3 on the game also says how far the sound carries.
    // From 26.4 one more thing comes with it, which is passed along unchanged.
    //? if >=26.4 {
    /*@Inject(method = "onPlaySound", at = @At("HEAD"), cancellable = true, require = 0)
    private void wavefront$subtitleArrives(SoundInstance sound, WeighedSoundEvents soundSet, float range, boolean flag, CallbackInfo ci) {
        if (Subtitles.intercept((SoundEventListener) (Object) this, sound, soundSet, range, flag)) ci.cancel();
    }
    *///?} else if >=1.20.3 {
    @Inject(method = "onPlaySound", at = @At("HEAD"), cancellable = true, require = 0)
    private void wavefront$subtitleArrives(SoundInstance sound, WeighedSoundEvents soundSet, float range, CallbackInfo ci) {
        if (Subtitles.intercept((SoundEventListener) (Object) this, sound, soundSet, range)) ci.cancel();
    }
    //?} else {
    /*@Inject(method = "onPlaySound", at = @At("HEAD"), cancellable = true, require = 0)
    private void wavefront$subtitleArrives(SoundInstance sound, WeighedSoundEvents soundSet, CallbackInfo ci) {
        if (Subtitles.intercept((SoundEventListener) (Object) this, sound, soundSet, 16f)) ci.cancel();
    }
    *///?}

    // When a subtitle's words are drawn: the colour may be greyed or tinted. The game renamed
    // this drawing call twice, hence the three versions.

    //? if >=26.1 {
    @Redirect(method = "extractRenderState", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;text(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V"))
    private void wavefront$subtitleColour(net.minecraft.client.gui.GuiGraphicsExtractor graphics, Font font, Component text, int x, int y, int colour) {
        graphics.text(font, text, x, y, Subtitles.colour(text, colour));
    }
    //?} else if >=1.21.6 {
    /*@Redirect(method = "render", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/GuiGraphics;drawString(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V"))
    private void wavefront$subtitleColour(net.minecraft.client.gui.GuiGraphics graphics, Font font, Component text, int x, int y, int colour) {
        graphics.drawString(font, text, x, y, Subtitles.colour(text, colour));
    }
    *///?} else {
    /*@Redirect(method = "render", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/GuiGraphics;drawString(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)I"))
    private int wavefront$subtitleColour(net.minecraft.client.gui.GuiGraphics graphics, Font font, Component text, int x, int y, int colour) {
        return graphics.drawString(font, text, x, y, Subtitles.colour(text, colour));
    }
    *///?}
}
