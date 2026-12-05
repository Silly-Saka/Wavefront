package com.redsmods.wavefront.mixin.client;

import com.mojang.blaze3d.audio.Channel;
import com.redsmods.wavefront.OpenALEffectsHandler;
import com.redsmods.wavefront.RaycastingHelper;
import com.redsmods.wavefront.RedSoundInstance;
import com.redsmods.wavefront.ReverbHelpers.LegacyReverb;
import com.redsmods.wavefront.config.Config;
import com.redsmods.wavefront.config.DebugType;
import com.redsmods.wavefront.storageclasses.SoundData;
import com.redsmods.wavefront.wrappers.RedPermeatedSoundInstance;
import com.redsmods.wavefront.wrappers.RedPositionedSoundInstance;
import com.redsmods.wavefront.wrappers.RedTickableInstance;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.ChannelAccess;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC10;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Map;

import static com.redsmods.wavefront.OpenALEffectsHandler.*;
import static com.redsmods.wavefront.RaycastingHelper.*;
import static org.lwjgl.openal.EXTEfx.*;

@Mixin(value = SoundEngine.class, priority = 9001) // its over 9000!!!!
public abstract class SoundSystemMixin {

    @Shadow
    private SoundManager soundManager;
    @Shadow
    private Map<SoundInstance, ChannelAccess.ChannelHandle> instanceToChannel;

    @Shadow public abstract void destroy();

    @Shadow public abstract void tick(boolean paused);

    // From Minecraft 1.21.6 on, playing a sound reports back how it went. Before that it reported nothing.
    //? if >=1.21.6 {
    @Inject(method = "play(Lnet/minecraft/client/resources/sounds/SoundInstance;)Lnet/minecraft/client/sounds/SoundEngine$PlayResult;", at = @At("HEAD"), cancellable = true)
    private void onSoundPlay(SoundInstance sound, CallbackInfoReturnable<SoundEngine.PlayResult> cir) {
    //?} else {
    /*@Inject(method = "play(Lnet/minecraft/client/resources/sounds/SoundInstance;)V", at = @At("HEAD"), cancellable = true)
    private void onSoundPlay(SoundInstance sound, CallbackInfo cir) {
    *///?}
        if (!fxHandler.efxInitialized) {
            fxHandler.initializeReverb();
        }

        if (isSoundBlacklisted(sound.toString())) return; // skip if in the overall blacklist

        if (!fxHandler.efxInitialized) return; // Skip if initialization failed

        Minecraft client = Minecraft.getInstance();
        // Add null checks
        if (client == null || client.player == null || client.level == null || sound == null || soundManager == null) {
            return;
        }

        // ignore UI sounds
        if (Config.getInstance().disableFXOnUI && sound.getSource() == SoundSource.MASTER) {
            return;
        }

        try {
            //? if >=26.3 {
            /*WeighedSoundEvents weightedSoundSet = sound.getOrResolve(soundManager); // load pitches and whatnot into the sound data
             *///?} else {
            WeighedSoundEvents weightedSoundSet = sound.resolve(soundManager); // load pitches and whatnot into the sound data
            //?}
            // A "relative" sound is placed around the listener's head rather than somewhere in the
            // world (menu clicks, music), so there is nothing for sound physics to work out for it.
            if (!(sound instanceof RedPositionedSoundInstance || sound instanceof RedTickableInstance) && sound.getAttenuation() != SoundInstance.Attenuation.NONE
                    && !sound.isRelative()) { // !replayList.contains(redSoundData)
                // Get sound coordinates
                double soundX = sound.getX();
                double soundY = sound.getY();
                double soundZ = sound.getZ();
                Vec3 soundPos = new Vec3(soundX, soundY, soundZ);
                double away = soundPos.subtract(playerEyePos).length();
                // The volume the mod will play it at, which also sets how far it carries.
                float played = sound.getVolume() * Math.max(1f, Config.getInstance().volumeMultiplier);
                // Sounds beyond the Processing Range are left to the game. Not the ones the game
                // plays to be heard from any distance, though (thunder): those are rare, and
                // left to the game they would arrive at once and unmuffled.
                if (Config.getInstance().procRange != -1 && away > Config.getInstance().procRange
                        && !wavefront.acoustics.Earshot.heardEverywhere(played)) {
                    return;
                }
                // Wavefront: a short sound too far away to be heard at all is left to the game as
                // well, which plays it silently. Rain on the surface far above a mine is the
                // usual case: seven sounds a second that nobody can hear.
                if (!(sound instanceof net.minecraft.client.resources.sounds.TickableSoundInstance) && !sound.isLooping()
                        && wavefront.acoustics.Earshot.outOf(away, played, sound.getSound().getAttenuationDistance())) {
                    return;
                }

                // Wavefront: a footstep or a growl stays put, but whoever made it may be running.
                wavefront.mc.Doppler.noteMaker(client.level, sound, soundPos);
                // Wavefront: and which way it was facing, for a voice (see SourceFacing).
                wavefront.mc.SourceFacing.noteSpeaker(client.level, sound, soundPos);
                // Wavefront: has the sound's recording listened to, in the background, to see whether it is a bang.
                wavefront.mc.SoundMeasures.want(sound);

                // Get sound ID
                String soundId = wavefront.mc.Platform.soundName(sound);

                // Create sound data object
                RedSoundInstance redSoundData = new RedSoundInstance(sound);
                SoundData soundData = new SoundData(redSoundData, soundPos, soundId);

                // ignore if size too big
                if (soundQueue.size() > Config.getInstance().maxSounds) {
                    return;
                }
                soundQueue.offer(soundData);
                notProcd.add(sound);
                // Wavefront: when the game made it, so it is played in the same rhythm (see SoundRhythm).
                wavefront.mc.SoundRhythm.made(sound);



                cir.cancel();
            } else if (Config.getInstance().usesPermeationPath() && sound instanceof RedPermeatedSoundInstance) {
//                System.out.println(sound);
                FXQueue.add((RedPermeatedSoundInstance) sound);
            } else {
//                System.out.println(sound);
            }
        } catch (Exception e) {
            // Log error but don't crash
            System.err.println("Error tracking sound: " + e.getMessage());
        }
    }

    @Inject(
            method = "tick(Z)V",
            at = @At(value = "INVOKE",
                    //? if >=1.21.6 {
                    target = "Lnet/minecraft/client/sounds/SoundEngine;tickInGameSound()V",
                    //?} else {
                    /*target = "Lnet/minecraft/client/sounds/SoundEngine;tickNonPaused()V",
                    *///?}
                    shift = At.Shift.AFTER)
    )
    private void onSoundTick(boolean paused, CallbackInfo ci) {
        Minecraft client = Minecraft.getInstance();
        if(client.level == null || client.player == null) {
            return;
        } // some error occurred
        // Wavefront: everything the mod does on the game's own thread each tick is timed, for
        // Show Timings and Automatic Quality.
        wavefront.mc.Timings.tickBegins();
        try {
            wavefront$soundTick(client, paused);
        } finally {
            wavefront.mc.Timings.tickEnds();
        }
    }

    @org.spongepowered.asm.mixin.Unique
    private int wavefront$tidyTicks = 0;

    @org.spongepowered.asm.mixin.Unique
    private void wavefront$soundTick(Minecraft client, boolean paused) {
        wavefront.mc.SoundRhythm.newTick();
        // Cast rays from player and detect entities
        wavefront.mc.LocalAir.tick(client.level, client.player, com.redsmods.wavefront.config.Config.getInstance().localAir);
        double speedOfSound = wavefront.mc.AcousticSolver.speedOfSoundAt(client.level, client.player.getEyePosition());
        wavefront.mc.Doppler.tick(client.player.getEyePosition(), paused, speedOfSound);
        wavefront.mc.ListenerState.tick(speedOfSound);
        wavefront.mc.BassLayer.tick(client.level, client.player.getEyePosition());
        wavefront.mc.TextureOpenness.tick();
        wavefront.mc.Visualiser.tick(client.level, client.player.getEyePosition());
        wavefront.mc.SoundDots.tick(client.player.getEyePosition());
        wavefront.mc.Subtitles.tick();
        RaycastingHelper.castBouncingRaysAndDetectSFX(client.level, client.player);
        RaycastingHelper.playQueuedObjects();

        if (!fxHandler.efxInitialized) {
            fxHandler.initializeReverb();
        }

        if (!fxHandler.efxInitialized) return; // Skip if initialization failed

        if (paused) {
            return;
        }
        while(!FXQueue.isEmpty()) {
            try {
                RedPermeatedSoundInstance sound = FXQueue.poll();
                ChannelAccess.ChannelHandle manager = instanceToChannel.get(sound);
                SourceManagerAccessor accessor = (SourceManagerAccessor) manager;
                Channel source = accessor.getChannel();
                int id = ((SourceAccessor) source).getSource();
                sound.setSource(id);
                sound.applyFilter(); // muffle (classic mode) or physics gains (Wavefront mode)
            } catch (Exception e) {
                if (Config.getInstance().debug != DebugType.OFF)
                    System.out.println("sourceID is invalid for a sound, non-issue" + e);
            }
        }

        // Wavefront: the blast wave's bass copies must stay out of the reverb. Forget the finished ones first.
        wavefront.mc.Blast.tidy(copy -> instanceToChannel.containsKey(copy));
        // Wavefront: forget the sounds that have finished. A sound that just plays out was never
        // taken off this list, so it grew by about seven entries a second in the rain, for good.
        if (++wavefront$tidyTicks >= 20) {
            wavefront$tidyTicks = 0;
            long now = System.nanoTime();
            soundPermInstanceMap.values().removeIf(s -> !instanceToChannel.containsKey(s)
                    && (s.alSource() != -1 || now - s.getCreatedNanos() > 30_000_000_000L));
        }
        if (Config.getInstance().reverb)
            updateActiveSources(); // Brute force reverb to ALL sounds
    }

    @ModifyVariable(method = "stop(Lnet/minecraft/client/resources/sounds/SoundInstance;)V", at = @At("HEAD"), argsOnly = true)
    private SoundInstance modifySoundParameter(SoundInstance sound) {
        if (!fxHandler.efxInitialized) return sound; // fx aren't init, most likely permeation isn't playing
        if(sound == null) return sound; // sorry, if some other mod kills their sound by using a mixin, i am not finna be held responsible, that's their own fault.
        soundQueue.remove(sound);
        SoundInstance customSound = soundInstanceMap.get(sound);
        RedPermeatedSoundInstance soundPermeation = soundPermInstanceMap.get(sound);
        if (soundPermeation != null) {
            soundPermeation.setStopped(true);
            soundPermeation.stopEchoes(); // each echo plays out its delay, then stops itself
        }
        soundInstanceMap.remove(sound);
        soundPermInstanceMap.remove(sound);

        // remove the permeation manually before using the default stop method
        ChannelAccess.ChannelHandle sourceManager = instanceToChannel.get(soundPermeation);
        if (sourceManager != null) {
            sourceManager.execute(Channel::stop);
        }

        // remove custom sounds
        ChannelAccess.ChannelHandle sourceManagerNormal = instanceToChannel.get(customSound);
        if (sourceManagerNormal != null) {
            sourceManagerNormal.execute(Channel::stop);
        }

        // Return the custom sound if it exists, otherwise return the original
        return sound; // if its null, welp. minecraft's code does handle if the custom sound ended up being ended properly so it should be fine, will fix null pointers hopefully though :)
    }

    // Add method to clean up orphaned sounds
    @Inject(method = "stopAll()V", at = @At("HEAD"))
    private void onStopAll(CallbackInfo ci) {
        soundQueue.clear();
        RaycastingHelper.forgetReadySounds(); // sounds worked out for a world being left must not play in the next
        wavefront.mc.BassLayer.clear();
        wavefront.mc.Subtitles.clear();
        wavefront.mc.Blast.clear();
    }

    /**
     * Update all currently active sources with reverb
     * This is a brute-force approach that works when source tracking is difficult
     */
    private static void updateActiveSources() {
        // Check if OpenAL context is available
        long context = ALC10.alcGetCurrentContext();
        if (context == 0) {
            return; // No context available
        }

        // Clear any existing errors
        AL10.alGetError();

        try {
            // Wavefront: the reverb is worked out once a tick (not once for every sound), then handed out.
            if (Config.getInstance().legacyReverb != LegacyReverb.VERSION140 && Config.getInstance().legacyReverb != LegacyReverb.VERSION100) {
                fxHandler.reverbTick();
            }
            // Get all generated OpenAL sources and apply reverb
            // This requires keeping track of source IDs or iterating through all possible sources

            // Brute force approach - check source IDs 1-256 (typical range)
            int playing = 0;
            wavefront.mc.Voices.countBegins();
            for (int sourceId = 1; sourceId <= 256; sourceId++) {
                if (AL10.alIsSource(sourceId)) {
                    // Check if source is playing
                    int state = AL10.alGetSourcei(sourceId, AL10.AL_SOURCE_STATE);
                    if (state == AL10.AL_PLAYING) {
                        playing++;
                        wavefront.mc.Voices.playingNow(sourceId);
                    }
                    if (state == AL10.AL_PLAYING || state == AL10.AL_PAUSED) {
                        if (wavefront.mc.Blast.dry(sourceId)) continue; // a blast wave copy: bass only, no reverb
                        if (Config.getInstance().legacyReverb == LegacyReverb.VERSION140)
                            fxHandler.applyLegacyReverbToSource(sourceId);
                        else if (Config.getInstance().legacyReverb == LegacyReverb.VERSION100) {
                            fxHandler.applyInitalLegacyReverbToSource(sourceId);
                        } else
                            fxHandler.applyReverbToSource(sourceId);

//                        System.out.println("Source ID: " + sourceId);
                    }
                }
            }
            wavefront.mc.Timings.voices = playing;
            wavefront.mc.Voices.countEnds();
        } catch (Exception e) {
            // Ignore errors
        }
    }

    private static void debugSourceCount() {
        int sourcesInUse = 0;
        for (int i = 1; i < 1000; i++) { // Check first 1000 IDs
            if (AL10.alIsSource(i)) {
                sourcesInUse++;
            }
        }
        System.out.println("Sources currently in use: " + sourcesInUse);
    }

    @Inject(method = "destroy()V", at = @At("HEAD"))
    private void onAudioEngineStop(CallbackInfo ci) {
        wavefront.mc.SoundMeasures.save();
        try {
            fxHandler.cleanupEFXResources();
        } catch (Throwable t) {
            System.err.println("[Wavefront] Error during EFX cleanup on destroy(): " + t);
        }
        // Critical: shut down the leaked non-daemon thread pools in
        // RaycastingHelper. Without this, 17 non-daemon threads stay parked
        // and the JVM cannot exit — triggering the post-main watchdog.
        try {
            RaycastingHelper.shutdown();
        } catch (Throwable t) {
            System.err.println("[Wavefront] Error during RaycastingHelper.shutdown() on destroy(): " + t);
        }
    }

    // The game only has this second way of shutting the sound engine down from Minecraft 1.20.3 on.
    //? if >=1.20.3 {
    @Inject(method = "emergencyShutdown()V", at = @At("HEAD"))
    private void onAudioEmergencyShutdown(CallbackInfo ci) {
        try {
            fxHandler.cleanupEFXResources();
        } catch (Throwable t) {
            System.err.println("[Wavefront] Error during EFX cleanup on emergencyShutdown(): " + t);
        }
        try {
            RaycastingHelper.shutdown();
        } catch (Throwable t) {
            System.err.println("[Wavefront] Error during RaycastingHelper.shutdown() on emergencyShutdown(): " + t);
        }
    }
    //?}

    @Inject(method = "loadLibrary()V", at = @At("TAIL"))
    private void onAudioEngineStart(CallbackInfo ci) {
        fxHandler.efxInitialized = false;
        fxHandler.initializeReverb();
        wavefront.mc.SoundClock.reset();
        wavefront.mc.SourceSize.reset();
        wavefront.mc.SoundRhythm.reset();
        wavefront.mc.Voices.reset();
        wavefront.mc.FlatRain.reset();
        wavefront.mc.SoundMeasures.reset();
        wavefront.mc.Doppler.reset();
        wavefront.mc.ListenerState.reset();
        wavefront.mc.Platform.reportStartUp();
    }

    private boolean isSoundBlacklisted(String soundName) {
        if (soundName == null || soundName.isEmpty()) {
            return false;
        }

        List<String> blacklist = Config.getInstance().soundBlacklist;
        if (blacklist == null || blacklist.isEmpty()) {
            return false;
        }

        // Check if any blacklist entry is contained in the sound name
        return blacklist.stream()
                .filter(entry -> entry != null && !entry.trim().isEmpty()) // filter out null/empty entries
                .anyMatch(entry -> soundName.toLowerCase().contains(entry.toLowerCase().trim()));
    }
}