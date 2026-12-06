package com.redsmods.wavefront.mixin.client;

import com.mojang.blaze3d.audio.Channel;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Wavefront: the game sets the loudness, pitch and position of every sound that can change
 * (a "tickable" sound) on every tick, changed or not, and the audio library then works that
 * sound out afresh. Every sound the mod plays is one of those, so with rain falling that was
 * dozens of sounds, twenty times a second; with Directional Audio on (which works out how each
 * sound reaches each ear) more than the audio could keep up with. Settings that have not changed
 * are now not passed on.
 */
//? if fabric {
@dev.kikugie.fletching_table.annotation.MixinEnvironment(type = dev.kikugie.fletching_table.annotation.MixinEnvironment.Env.CLIENT)
//?}
@Mixin(Channel.class)
public abstract class ChannelQuietMixin {
    @org.spongepowered.asm.mixin.Shadow @org.spongepowered.asm.mixin.Final private int source;

    /** Wavefront: rain with Directional Audio on is given a ready-made left-right copy instead (see FlatRain). */
    @Inject(method = "attachStaticBuffer", at = @At("HEAD"), cancellable = true)
    private void wavefront$flatRain(com.mojang.blaze3d.audio.SoundBuffer buffer, CallbackInfo ci) {
        if (wavefront.mc.FlatRain.attach(source)) ci.cancel();
    }

    @Unique private float wavefront$volume = Float.NaN;
    @Unique private float wavefront$pitch = Float.NaN;
    @Unique private double wavefront$x = Double.NaN, wavefront$y = Double.NaN, wavefront$z = Double.NaN;

    @Inject(method = "setVolume", at = @At("HEAD"), cancellable = true)
    private void wavefront$sameVolume(float volume, CallbackInfo ci) {
        if (volume == wavefront$volume) {
            ci.cancel();
            wavefront.mc.AudioUpdates.skipped.incrementAndGet();
            return;
        }
        wavefront.mc.AudioUpdates.passed.incrementAndGet();
        wavefront$volume = volume;
    }

    @Inject(method = "setPitch", at = @At("HEAD"), cancellable = true)
    private void wavefront$samePitch(float pitch, CallbackInfo ci) {
        if (pitch == wavefront$pitch) {
            ci.cancel();
            wavefront.mc.AudioUpdates.skipped.incrementAndGet();
            return;
        }
        wavefront.mc.AudioUpdates.passed.incrementAndGet();
        wavefront$pitch = pitch;
    }

    @Inject(method = "setSelfPosition", at = @At("HEAD"), cancellable = true)
    private void wavefront$samePosition(Vec3 position, CallbackInfo ci) {
        if (position.x == wavefront$x && position.y == wavefront$y && position.z == wavefront$z) {
            ci.cancel();
            wavefront.mc.AudioUpdates.skipped.incrementAndGet();
            return;
        }
        wavefront.mc.AudioUpdates.passed.incrementAndGet();
        wavefront$x = position.x;
        wavefront$y = position.y;
        wavefront$z = position.z;
    }
}
