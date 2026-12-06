package com.redsmods.wavefront.mixin.client;

import lombok.experimental.Delegate;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.ChannelAccess;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import java.util.Set;

import static com.redsmods.wavefront.RaycastingHelper.*;

//? if fabric {
@dev.kikugie.fletching_table.annotation.MixinEnvironment(type = dev.kikugie.fletching_table.annotation.MixinEnvironment.Env.CLIENT)
//?}
@Mixin(value = SoundEngine.class, priority = 9002)
public abstract class ShadowInstanceToChannelMixin {

    @Shadow
    @Mutable
    private Map<SoundInstance, ChannelAccess.ChannelHandle> instanceToChannel;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void simulated$wrapInstanceToChannel(CallbackInfo ci) {
        Map<SoundInstance, ChannelAccess.ChannelHandle> original = this.instanceToChannel;
        this.instanceToChannel = new java.util.AbstractMap<>() {

            @Override
            public boolean containsKey(Object key) {
                if (key == null) return false;
                if (original.containsKey(key)) return true;
                // Check SPP's remap — if original was wrapped, find the wrapper
                if (notProcd.contains(key)) return true;
                SoundInstance wrapped = soundInstanceMap.get((SoundInstance) key);
                if (wrapped == null) wrapped = soundPermInstanceMap.get((SoundInstance) key);
                return wrapped != null && original.containsKey(wrapped);
            }

            // Also handle get() so channel handles are still retrievable
            @Override
            public ChannelAccess.ChannelHandle get(Object key) {
                if (key == null) return null;
                ChannelAccess.ChannelHandle handle = original.get(key);
                if (handle != null) return handle;
                SoundInstance wrapped = soundInstanceMap.get((SoundInstance) key);
                if (wrapped == null) wrapped = soundPermInstanceMap.get((SoundInstance) key);
                return wrapped != null ? original.get(wrapped) : null;
            }

            // there's prolly a way to @Delegate, but I lowk don't understand how to do allat
            @Override
            public ChannelAccess.ChannelHandle put(SoundInstance key,
                                                   ChannelAccess.ChannelHandle value) {
                // Wavefront: the size of the sound's source, set on every channel handed out, so a
                // channel used for weather before is a point again for whatever plays on it next.
                if (value != null) {
                    try {
                        int source = ((SourceAccessor) ((SourceManagerAccessor) value).getChannel()).getSource();
                        wavefront.mc.SourceSize.set(source, key instanceof com.redsmods.wavefront.wrappers.RedPermeatedSoundInstance sized ? sized.getSpread() : 0f);
                        com.redsmods.wavefront.RaycastingHelper.fxHandler.sourceHandedOut(source, key instanceof com.redsmods.wavefront.wrappers.RedPermeatedSoundInstance);
                        wavefront.mc.Voices.handedOut(source, key);
                        if (key instanceof com.redsmods.wavefront.wrappers.RedPermeatedSoundInstance flat) {
                            wavefront.mc.FlatRain.handedOut(source, flat.getSound(), flat.getFlatPlace());
                        } else {
                            wavefront.mc.FlatRain.handedOut(source, null, -1);
                        }
                    } catch (Throwable ignored) {
                        // the sound is a point, as the game would have it
                    }
                }
                // Wavefront: Minecraft stores the channel here just before it queues the sound to
                // start, so this is the moment to say when that channel should start.
                if (value != null && key instanceof com.redsmods.wavefront.wrappers.RedPermeatedSoundInstance timed
                        && (timed.getStartNanos() != 0L || timed.getFollowSource() > 0)) {
                    try {
                        int source = ((SourceAccessor) ((SourceManagerAccessor) value).getChannel()).getSource();
                        if (timed.getFollowSource() > 0) {
                            // An echo joining a sound that is already playing: start partway through, in step with it.
                            wavefront.mc.SoundClock.follow(source, timed.getFollowSource(), timed.getFollowLag());
                        } else {
                            wavefront.mc.SoundClock.schedule(source, timed.getStartNanos());
                        }
                    } catch (Throwable ignored) {
                        // without a start time the sound simply starts straight away
                    }
                }
                return original.put(key, value);
            }

            @Override
            public ChannelAccess.ChannelHandle remove(Object key) {
                return original.remove(key);
            }

            @Override
            public Set<Entry<SoundInstance, ChannelAccess.ChannelHandle>> entrySet() {
                return original.entrySet();
            }

            @Override
            public Set<SoundInstance> keySet() {
                return original.keySet();
            }

            @Override
            public int size() {
                return original.size();
            }

            @Override
            public void clear() {
                original.clear();
            }
        };
    }
}