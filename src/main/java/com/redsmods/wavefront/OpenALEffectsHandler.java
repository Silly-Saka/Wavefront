package com.redsmods.wavefront;

import com.redsmods.wavefront.ReverbHelpers.EnhancedReverbData;
import com.redsmods.wavefront.ReverbHelpers.ReverbConstants;
import com.redsmods.wavefront.config.Config;
import com.redsmods.wavefront.config.DebugType;
import com.redsmods.wavefront.wrappers.RedPermeatedSoundInstance;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.openal.AL11;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.EXTEfx;

import java.util.logging.Logger;

import static com.redsmods.wavefront.RaycastingHelper.*;
import static org.joml.Math.lerp;
import static org.lwjgl.openal.EXTEfx.*;

public class OpenALEffectsHandler {
    private int auxFXSlot = 0;
    private int reverbEffect = 0;
    private int muffleFilter = 0;
    private int sendFilter = 0;
    public boolean efxInitialized = false;
    private int directBlockFilter;
    // Wavefront: a filter with separate bass and treble controls, created the first time it is needed.
    private int bandFilter = 0;
    private boolean bandFilterFailed = false;
    // Wavefront: a second effect channel that passes only bass, created the first time it is needed.
    private int bassSlot = 0, bassEffect = 0, bassSendFilter = 0;
    private boolean bassFailed = false;
    /** The equaliser on the bass channel lifts bass by this much (18 dB, the most OpenAL allows)... */
    private static final float BASS_LIFT = 7.943f;
    /** ...and the channel's own volume brings it down again, so mids and treble end up 18 dB or more below the bass. */
    private static final float BASS_SLOT_GAIN = 0.5f;

    public int getDirectBlockFilter() { return directBlockFilter; }

    /**
     * Apply reverb settings to a specific OpenAL source
     */
    /** Wavefront: the reverb level takes about this long (seconds) to get two thirds of the way to a new value. */
    private static final double REVERB_GLIDE_SECONDS = 0.5;
    private float reverbSend = -1f, reverbSendHF = -1f;
    private long reverbSendAt = 0L;

    /**
     * Moves the reverb level towards the value just worked out, by an amount that depends on
     * how much time has gone by. It is called once for every playing sound each tick; going
     * by the clock means those calls together move it no further than one would.
     */
    private float[] glideReverbSend(float gain, float gainHF) {
        long now = System.nanoTime();
        if (reverbSend < 0f || now - reverbSendAt > 5_000_000_000L) {
            // The first time, or after a long pause: nothing to glide from.
            reverbSend = gain;
            reverbSendHF = gainHF;
        } else {
            double seconds = (now - reverbSendAt) / 1e9;
            float step = (float) (1.0 - Math.exp(-seconds / REVERB_GLIDE_SECONDS));
            reverbSend += (gain - reverbSend) * step;
            reverbSendHF += (gainHF - reverbSendHF) * step;
        }
        reverbSendAt = now;
        return new float[]{reverbSend, reverbSendHF};
    }

    // ------------------------------------------------------------------ Wavefront: reverb that follows the surroundings

    /** Reverb settings worked out from the last finished round, in the order pushReverb() hands them over. */
    private float[] reverbTarget = null;
    /** What the effect channel was last given. */
    private float[] reverbApplied = null;
    private float[] reverbSendTarget = null;
    private long reverbRound = -1, reverbPushedAt = 0L;
    /** The effect channel is given new settings at most this often. */
    private static final long REVERB_PUSH_NANOS = 500_000_000L;
    /** Each time, the settings go this part of the way to the newly worked-out ones. */
    private static final float REVERB_PUSH_PART = 0.5f;

    /**
     * Called once a tick, before the sounds are given their reverb.
     *
     * The reverb used to be worked out once for every playing sound every tick, from whatever
     * part of a round of rays had come in so far, and the result was never handed to the effect
     * channel at all: the channel kept the settings it started with, a medium room with a
     * fifteen-second decay. Every sound, rain and thunder included, went into that long tail,
     * outdoors as much as in, and was heard as a hiss after each one. Now the reverb is worked
     * out once from each finished round, and the channel is moved towards it twice a second.
     */
    public void reverbTick() {
        try {
            long round = RaycastingHelper.completedRounds();
            if (round != reverbRound) {
                reverbRound = round;
                computeReverb();
            }
            pushReverb();
        } catch (Exception e) {
            // reverb stays as it was
        }
    }

    private void pushReverb() {
        float[] target = reverbTarget;
        if (target == null || auxFXSlot == 0 || !EXTEfx.alIsAuxiliaryEffectSlot(auxFXSlot)) return;
        long now = System.nanoTime();
        if (reverbApplied != null && now - reverbPushedAt < REVERB_PUSH_NANOS) return;
        float[] next = new float[target.length];
        boolean changed = reverbApplied == null;
        for (int i = 0; i < target.length; i++) {
            float from = reverbApplied == null ? target[i] : reverbApplied[i];
            next[i] = from + (target[i] - from) * REVERB_PUSH_PART;
            if (Math.abs(next[i] - from) > 0.02f * Math.max(0.05f, Math.abs(from))) changed = true;
        }
        if (!changed) return;
        reverbPushedAt = now;
        reverbApplied = next;
        alEffectf(reverbEffect, AL_EAXREVERB_DENSITY, next[0]);
        alEffectf(reverbEffect, AL_EAXREVERB_DIFFUSION, next[1]);
        alEffectf(reverbEffect, AL_EAXREVERB_GAIN, next[2]);
        alEffectf(reverbEffect, AL_EAXREVERB_GAINHF, next[3]);
        alEffectf(reverbEffect, AL_EAXREVERB_GAINLF, next[4]);
        alEffectf(reverbEffect, AL_EAXREVERB_DECAY_TIME, next[5]);
        alEffectf(reverbEffect, AL_EAXREVERB_DECAY_HFRATIO, next[6]);
        alEffectf(reverbEffect, AL_EAXREVERB_DECAY_LFRATIO, next[7]);
        alEffectf(reverbEffect, AL_EAXREVERB_REFLECTIONS_GAIN, next[8]);
        alEffectf(reverbEffect, AL_EAXREVERB_REFLECTIONS_DELAY, next[9]);
        alEffectf(reverbEffect, AL_EAXREVERB_LATE_REVERB_GAIN, next[10]);
        alEffectf(reverbEffect, AL_EAXREVERB_LATE_REVERB_DELAY, next[11]);
        alEffectf(reverbEffect, AL_EAXREVERB_AIR_ABSORPTION_GAINHF, next[12]);
        alEffectf(reverbEffect, AL_EAXREVERB_ROOM_ROLLOFF_FACTOR, next[13]);
        alEffectf(reverbEffect, AL_EAXREVERB_ECHO_TIME, next[14]);
        alEffectf(reverbEffect, AL_EAXREVERB_ECHO_DEPTH, next[15]);
        alEffectf(reverbEffect, AL_EAXREVERB_MODULATION_TIME, next[16]);
        alEffectf(reverbEffect, AL_EAXREVERB_MODULATION_DEPTH, next[17]);
        alEffectf(reverbEffect, AL_EAXREVERB_HFREFERENCE, next[18]);
        alEffectf(reverbEffect, AL_EAXREVERB_LFREFERENCE, next[19]);
        // Settings changed on an effect only reach the sound once it is loaded into the channel again.
        EXTEfx.alAuxiliaryEffectSloti(auxFXSlot, EXTEfx.AL_EFFECTSLOT_EFFECT, reverbEffect);
        AL11.alGetError(); // a refused setting must never interrupt audio
    }

    /** Gives one playing sound its share of the reverb, as worked out by reverbTick(). */
    public void applyReverbToSource(int sourceId) {
        try {
            float[] send = reverbSendTarget;
            if (send == null || auxFXSlot == 0) return;
            float[] glided = glideReverbSend(send[0], send[1]);
            float[] before = sentReverb.get(sourceId);
            if (before != null && same(before[0], glided[0]) && same(before[1], glided[1])) {
                wavefront.mc.AudioUpdates.skipped.incrementAndGet();
                return;
            }
            wavefront.mc.AudioUpdates.passed.incrementAndGet();
            sentReverb.put(sourceId, new float[]{glided[0], glided[1]});
            EXTEfx.alFilterf(sendFilter, EXTEfx.AL_LOWPASS_GAIN, glided[0]);
            EXTEfx.alFilterf(sendFilter, EXTEfx.AL_LOWPASS_GAINHF, glided[1]);
            AL11.alSource3i(sourceId, EXTEfx.AL_AUXILIARY_SEND_FILTER, auxFXSlot, 0, sendFilter);
        } catch (Exception e) {
            // A failed update must never interrupt audio.
        }
    }

    /**
     * Wavefront: works the reverb out from the last finished round of rays. Returns false if
     * there is nothing to go on yet.
     */
    private boolean computeReverb() {
        try {
            // Get enhanced reverb data
            EnhancedReverbData reverbData = RaycastingHelper.getEnhancedReverbData();

            if (Config.getInstance().reverbTuning == DebugType.CHAT) {
                wavefront.mc.Platform.tell(Component.literal(reverbData.toString()), false);
            } else if (Config.getInstance().reverbTuning == DebugType.ACTION_BAR) {
                wavefront.mc.Platform.tell(Component.literal(reverbData.toString()), true);
            }

            if (RaycastingHelper.getDistanceFromWallEchoDenom() == 0 ||
                    RaycastingHelper.getReverbDenom() == 0 ||
                    RaycastingHelper.getOutdoorLeakDenom() == 0) {
                return false;
            }

            if (!EXTEfx.alIsAuxiliaryEffectSlot(auxFXSlot)) {
                System.err.println("auxFXSlot " + auxFXSlot + " is not valid in the current context");
                cleanupEFXResources();
                initializeReverb();
                return false;
            }

            float wallDistance = (float) (RaycastingHelper.getDistanceFromWallEcho() / RaycastingHelper.getDistanceFromWallEchoDenom());
            float reverbStrength = (float) RaycastingHelper.getReverbStrength() / RaycastingHelper.getReverbDenom();
            float weightedReverbStrength = (float) RaycastingHelper.getWeightedReverbStrength() / RaycastingHelper.getReverbDenom();
            float outdoorLeakPercent = (float) RaycastingHelper.getOutdoorLeak() / RaycastingHelper.getOutdoorLeakDenom();
            float earlyReflectionRatio = (float) RaycastingHelper.getEarlyReflectionRatio();

            float rt60 = (float) reverbData.rt60;
            float roomSize = (float) reverbData.roomSize;
            float absorption = (float) reverbData.absorption;
            float earlyReflectionDelay = (float) reverbData.earlyReflectionDelay;
            float lateReflectionStrength = (float) reverbData.lateReflectionStrength;
            boolean isIndoors = reverbData.isIndoors;

            wallDistance = clamp(wallDistance, ReverbConstants.MIN_WALL_DISTANCE, ReverbConstants.MAX_WALL_DISTANCE);
            reverbStrength = clamp(reverbStrength, 0.0f, 1.0f);
            weightedReverbStrength = clamp(weightedReverbStrength, 0.0f, 1.0f);
            outdoorLeakPercent = clamp(outdoorLeakPercent, 0.0f, 1.0f);
            earlyReflectionRatio = clamp(earlyReflectionRatio, 0.0f, 1.0f);
//            rt60 = clamp(rt60, ReverbConstants.MIN_RT60, ReverbConstants.MAX_RT60);
            roomSize = clamp(roomSize, ReverbConstants.MIN_ROOM_SIZE, ReverbConstants.MAX_ROOM_SIZE);
            absorption = clamp(absorption, ReverbConstants.MIN_ABSORPTION, ReverbConstants.MAX_ABSORPTION);
            earlyReflectionDelay = clamp(earlyReflectionDelay, ReverbConstants.MIN_EARLY_REFLECTION_DELAY, ReverbConstants.MAX_EARLY_REFLECTION_DELAY);
            lateReflectionStrength = clamp(lateReflectionStrength, 0.0f, 1.0f);

            float enclosureFactor = isIndoors ? (1.0f - outdoorLeakPercent) * Config.getInstance().indoorBias :
                    Math.max(0.0f, (reverbStrength - outdoorLeakPercent)) * Config.getInstance().outdoorBias;
            enclosureFactor = clamp(enclosureFactor, 0.0f, 1.0f);

            float opennessFactor = 1.0f - enclosureFactor;

            float estimatedVolume = roomSize * roomSize * roomSize * Config.getInstance().roomVolumeMultiplier;
            float estimatedSurfaceArea = Config.getInstance().surfaceAreaMultiplier * roomSize * roomSize;
            float surfaceToVolumeRatio = estimatedSurfaceArea / Math.max(estimatedVolume, 1.0f);
            surfaceToVolumeRatio = clamp(surfaceToVolumeRatio, ReverbConstants.MIN_SURFACE_TO_VOLUME_RATIO, ReverbConstants.MAX_SURFACE_TO_VOLUME_RATIO);

// Material-based absorption (WIP)
            float dynamicAbsorption = absorption;
            float totalAbsorption = estimatedSurfaceArea * dynamicAbsorption;

            float calculatedRT60 = rt60;
            if (calculatedRT60 < ReverbConstants.MIN_RT60 || calculatedRT60 > ReverbConstants.MAX_RT60) {
                calculatedRT60 = Config.getInstance().rt60SabineConstant * estimatedVolume / Math.max(totalAbsorption, Config.getInstance().minTotalAbsorption);
                calculatedRT60 = clamp(calculatedRT60, ReverbConstants.MIN_CALCULATED_RT60, ReverbConstants.MAX_CALCULATED_RT60);
            }

            float effectiveDecayTime = calculatedRT60 * enclosureFactor;
            effectiveDecayTime = clamp(effectiveDecayTime, ReverbConstants.MIN_EFFECTIVE_DECAY_TIME, ReverbConstants.MAX_EFFECTIVE_DECAY_TIME);

            float distanceAttenuation = 1.0f / (1.0f + wallDistance * Config.getInstance().distanceAttenuationLinear +
                    wallDistance * wallDistance * Config.getInstance().distanceAttenuationQuadratic);

            float airAbsorptionFactor = 1.0f - (wallDistance * Config.getInstance().airAbsorptionRate);
            airAbsorptionFactor = clamp(airAbsorptionFactor, Config.getInstance().minAirAbsorption, 1.0f);

            float decayHfRatio = (1.0f - dynamicAbsorption) * airAbsorptionFactor * enclosureFactor;
            decayHfRatio = clamp(decayHfRatio, ReverbConstants.MIN_DECAY_HF_RATIO, ReverbConstants.MAX_DECAY_HF_RATIO);

            float reflectionsDelay = earlyReflectionDelay;
            float reflectionsGain = earlyReflectionRatio * reverbStrength * enclosureFactor * distanceAttenuation * Config.getInstance().globalReverbIntensity;
            reflectionsGain = clamp(reflectionsGain, ReverbConstants.MIN_REFLECTIONS_GAIN, ReverbConstants.MAX_REFLECTIONS_GAIN);

            float lateReverbDelay = earlyReflectionDelay * Config.getInstance().lateReverbDelayMultiplier + (roomSize / Config.getInstance().soundSpeed);
            lateReverbDelay = clamp(lateReverbDelay, ReverbConstants.MIN_LATE_REVERB_DELAY, ReverbConstants.MAX_LATE_REVERB_DELAY);

            float lateReverbGain = lateReflectionStrength * enclosureFactor * distanceAttenuation * Config.getInstance().globalReverbIntensity;
            lateReverbGain = clamp(lateReverbGain, ReverbConstants.MIN_LATE_REVERB_GAIN, ReverbConstants.MAX_LATE_REVERB_GAIN);

            float roomComplexity = Math.min(1.0f, surfaceToVolumeRatio / Config.getInstance().roomComplexityDivisor);

// NEW: Room size scaling factors
            float roomSizeScaling = 1.0f;
            float smallRoomReduction = 1.0f;
            float volumeBasedReduction = 1.0f;

            if (roomSize < 0.5f) {
                // Tiny rooms (closets, small bathrooms): dramatic reduction
                roomSizeScaling = 0.05f;
                smallRoomReduction = 0.1f;
                volumeBasedReduction = 0.1f;
            } else if (roomSize < 2.0f) {
                // Very small rooms: significant reduction
                roomSizeScaling = 0.15f;
                smallRoomReduction = 0.25f;
                volumeBasedReduction = 0.3f;
            } else if (roomSize < 5.0f) {
                // Small rooms: moderate reduction
                roomSizeScaling = 0.4f;
                smallRoomReduction = 0.5f;
                volumeBasedReduction = 0.6f;
            } else if (roomSize < 20.0f) {
                // Medium rooms: slight reduction
                roomSizeScaling = 0.7f;
                smallRoomReduction = 0.8f;
                volumeBasedReduction = 0.8f;
            }
            float actualVolumeReduction = Math.max(0.1f, Math.min(1.0f, estimatedVolume / 500.0f));
            volumeBasedReduction *= actualVolumeReduction;

            float roomSizeEmphasis = roomSize < 10.0f ? Config.getInstance().smallRoomEmphasis * smallRoomReduction : Config.getInstance().largeRoomEmphasis;

            float diffusion = lerp(Config.getInstance().minDiffusion, Config.getInstance().maxDiffusion,
                    roomComplexity * Config.getInstance().diffusionComplexityWeight *
                            enclosureFactor * Config.getInstance().diffusionEnclosureWeight *
                            weightedReverbStrength * Config.getInstance().diffusionReverbWeight *
                            roomSizeEmphasis);
            diffusion = clamp(diffusion, 0.1f, 1.0f);

            float density = lerp(Config.getInstance().minDensity, 1.0f,
                    enclosureFactor * (1.0f - roomSize / Config.getInstance().densityRoomSizeFactor) * roomSizeEmphasis);
            density = clamp(density, 0.1f, 1.0f);

            float overallGain = enclosureFactor * distanceAttenuation * roomSizeScaling * volumeBasedReduction *
                    (Config.getInstance().baseReverbGain + reverbStrength * Config.getInstance().reverbGainMultiplier) *
                    Config.getInstance().globalReverbIntensity;
            overallGain = clamp(overallGain, 0.0f, Config.getInstance().maxOverallGain);
            if (wavefront.acoustics.Atmosphere.vacuum()) overallGain = 0f; // no air, no room sound

            float gainHF = (1.0f - dynamicAbsorption) * airAbsorptionFactor * enclosureFactor;
            gainHF = clamp(gainHF, 0.1f, 1.0f);

            float airAbsorptionHF = airAbsorptionFactor * enclosureFactor + opennessFactor * Config.getInstance().outdoorHfLeak;
            airAbsorptionHF = clamp(airAbsorptionHF, ReverbConstants.MIN_AIR_ABSORPTION_HF, ReverbConstants.MAX_AIR_ABSORPTION_HF);

            float roomRolloff = lerp(1.0f, 0.0f, enclosureFactor) * (roomSize / Config.getInstance().roomRolloffSizeFactor);
            roomRolloff = clamp(roomRolloff, ReverbConstants.MIN_ROOM_ROLLOFF, ReverbConstants.MAX_ROOM_ROLLOFF);

            // Wavefront: how much of every sound goes into the reverb. It is worked out afresh from
            // the listener's surroundings several times a second, and used as it came it jumped
            // about whenever the listener moved: past a tree, over a ledge. Every sound's reverb
            // then came and went with it, which was heard as rain stuttering and thunder
            // crackling while walking. A real space's reverb changes gradually as you walk
            // through it, so the level now glides to each new value over about a second.
            float sendFilterGain = overallGain;
            float sendFilterGainHF = gainHF * Config.getInstance().sendFilterHfReduction;

            float echoDensity = lerp(1.0f, 0.4f, roomSize / Config.getInstance().densityRoomSizeFactor) * enclosureFactor;
            echoDensity = clamp(echoDensity, 0.1f, 1.0f);

            float modulationTime = clamp(roomSize * Config.getInstance().modulationTimeMultiplier, ReverbConstants.MIN_MODULATION_TIME, ReverbConstants.MAX_MODULATION_TIME);
            float modulationDepth = clamp(enclosureFactor * Config.getInstance().modulationDepthMultiplier, ReverbConstants.MIN_MODULATION_DEPTH, ReverbConstants.MAX_MODULATION_DEPTH);

            float hfReference = clamp(Config.getInstance().baseHfReference - roomSize * Config.getInstance().hfRoomSizeFactor,
                    ReverbConstants.MIN_HF_REFERENCE, ReverbConstants.MAX_HF_REFERENCE);
            float lfReference = clamp(Config.getInstance().baseLfReference - roomSize * Config.getInstance().lfRoomSizeFactor,
                    ReverbConstants.MIN_LF_REFERENCE, ReverbConstants.MAX_LF_REFERENCE);

            float gainLF = clamp(1.0f - dynamicAbsorption * Config.getInstance().dynamicAbsorptionLfFactor, ReverbConstants.MIN_GAIN_LF, ReverbConstants.MAX_GAIN_LF);

            float decayLfRatio = clamp(decayHfRatio * Config.getInstance().decayLfMultiplier,
                    ReverbConstants.MIN_DECAY_HF_RATIO, ReverbConstants.MAX_DECAY_HF_RATIO);

            float echoTime = clamp(roomSize * Config.getInstance().echoTimeMultiplier,
                    ReverbConstants.MIN_ECHO_TIME, ReverbConstants.MAX_ECHO_TIME);
            float echoDepth = clamp(echoDensity * Config.getInstance().echoDepthMultiplier,
                    ReverbConstants.MIN_ECHO_DEPTH, ReverbConstants.MAX_ECHO_DEPTH);

            // FIXED: Apply room size scaling to reflection gains and decay time
            reflectionsGain *= roomSizeScaling;
            reflectionsGain = clamp(reflectionsGain, ReverbConstants.MIN_REFLECTIONS_GAIN, ReverbConstants.MAX_REFLECTIONS_GAIN);

            lateReverbGain *= roomSizeScaling;
            lateReverbGain = clamp(lateReverbGain, ReverbConstants.MIN_LATE_REVERB_GAIN, ReverbConstants.MAX_LATE_REVERB_GAIN);

            effectiveDecayTime *= roomSizeScaling;
            effectiveDecayTime = clamp(effectiveDecayTime, ReverbConstants.MIN_EFFECTIVE_DECAY_TIME, ReverbConstants.MAX_EFFECTIVE_DECAY_TIME);

// Wavefront: kept, and handed to the effect channel by pushReverb() (see there).
            reverbSendTarget = new float[]{sendFilterGain, sendFilterGainHF};
            reverbTarget = new float[]{density, diffusion, overallGain, gainHF, gainLF, effectiveDecayTime, decayHfRatio,
                    decayLfRatio, reflectionsGain, reflectionsDelay, lateReverbGain, lateReverbDelay, airAbsorptionHF,
                    roomRolloff, echoTime, echoDepth, modulationTime, modulationDepth, hfReference, lfReference};
            return true;

        } catch (Exception e) {
            System.err.println("Error applying dynamic reverb: " + e.getMessage());
            return false;
        }
    }

    public void applyLegacyReverbToSource(int sourceId) {
        try {
            if (getDistanceFromWallEchoDenom() == 0 || getReverbDenom() == 0 || getOutdoorLeakDenom() == 0)
                return;

            float wallDistance = (float) (RaycastingHelper.getDistanceFromWallEcho() / RaycastingHelper.getDistanceFromWallEchoDenom());
            float occlusionPercent = (float) RaycastingHelper.getReverbStrength() / RaycastingHelper.getReverbDenom();
            occlusionPercent = 1.0f - occlusionPercent;
            float outdoorLeakPercent = (float) RaycastingHelper.getOutdoorLeak() / RaycastingHelper.getOutdoorLeakDenom();
            outdoorLeakPercent = outdoorLeakPercent * 2;

            float distanceMeters     = clamp(wallDistance, 1.0f, 100.0f);
            occlusionPercent   = 1 - clamp(occlusionPercent+outdoorLeakPercent, 0.0f, 1.0f);
            outdoorLeakPercent = clamp(outdoorLeakPercent, 0.0f, 1.0f);

            float dryFactor = 1.0f - outdoorLeakPercent; // 0 = fully outdoor, 1 = fully indoor
            float speedOfSound = 343.0f;

            float wallDelay = (distanceMeters * 2.0f) / speedOfSound;

            float decayTime        = clamp(wallDelay * 5.0f * dryFactor, 0.1f, 6.0f);
            float reflectionsDelay = clamp(wallDelay * 0.5f, 0.005f, 0.05f);
            float lateReverbDelay  = clamp(wallDelay, 0.01f, 0.1f);

            float decayHfRatio     = lerp(0.5f, 1.3f, (1.0f - occlusionPercent) * dryFactor);
            float diffusion        = lerp(0.3f, 1.0f, dryFactor * (1.0f - occlusionPercent));
            float gainHF           = lerp(0.05f, 0.9f, (1.0f - occlusionPercent) * dryFactor);

            float reflectionsGain  = lerp(0.0f, 0.7f, dryFactor);
            float lateReverbGain   = lerp(0.0f, 1.0f, dryFactor);

            float density          = lerp(0.3f, 1.0f, dryFactor);
            float gain             = lerp(0.05f, 0.3f, dryFactor);
            float airAbsorptionHF  = lerp(0.95f, 0.99f, dryFactor);
            float roomRolloff      = 0.4f;

            // Apply to OpenAL effect
            EXTEfx.alFilterf(sendFilter, EXTEfx.AL_LOWPASS_GAIN, gain);
            EXTEfx.alFilterf(sendFilter, EXTEfx.AL_LOWPASS_GAINHF, 1.0f);
            alEffectf(reverbEffect, AL_EAXREVERB_DENSITY,                density);
            alEffectf(reverbEffect, AL_EAXREVERB_GAIN,                   gain);
            alEffectf(reverbEffect, AL_EAXREVERB_AIR_ABSORPTION_GAINHF,  airAbsorptionHF);
            alEffectf(reverbEffect, AL_EAXREVERB_ROOM_ROLLOFF_FACTOR,    roomRolloff);
            alEffectf(reverbEffect, AL_EAXREVERB_DECAY_TIME,         decayTime);
            alEffectf(reverbEffect, AL_EAXREVERB_DECAY_HFRATIO,      decayHfRatio);
            alEffectf(reverbEffect, AL_EAXREVERB_DIFFUSION,          diffusion);
            alEffectf(reverbEffect, AL_EAXREVERB_GAINHF,             gainHF);
            alEffectf(reverbEffect, AL_EAXREVERB_REFLECTIONS_DELAY,  reflectionsDelay);
            alEffectf(reverbEffect, AL_EAXREVERB_LATE_REVERB_DELAY,  lateReverbDelay);
            alEffectf(reverbEffect, AL_EAXREVERB_REFLECTIONS_GAIN,   reflectionsGain);
            alEffectf(reverbEffect, AL_EAXREVERB_LATE_REVERB_GAIN,   lateReverbGain);
            AL11.alSource3i(sourceId, EXTEfx.AL_AUXILIARY_SEND_FILTER, auxFXSlot, 0, sendFilter);
        } catch (Exception e) {
        }
    }

    public void applyInitalLegacyReverbToSource(int sourceId) {
        try {
            float wallDistance = (float) (RaycastingHelper.getDistanceFromWallEcho() / RaycastingHelper.getDistanceFromWallEchoDenom());
            float occlusionPercent = (float) RaycastingHelper.getReverbStrength() / RaycastingHelper.getReverbDenom();
            float outdoorLeakPercent = (float) RaycastingHelper.getOutdoorLeak() / RaycastingHelper.getOutdoorLeakDenom();

//            System.out.println(occlusionPercent +" " + wallDistance + " " + outdoorLeakPercent);

            float distanceMeters     = clamp(wallDistance, 1.0f, 100.0f);
            occlusionPercent   = 1 - clamp(occlusionPercent+outdoorLeakPercent, 0.0f, 1.0f);
            outdoorLeakPercent = clamp(outdoorLeakPercent, 0.0f, 1.0f);

            float dryFactor = 1.0f - outdoorLeakPercent; // 0 = fully outdoor, 1 = fully indoor
            float speedOfSound = 343.0f;

            float wallDelay = (distanceMeters * 2.0f) / speedOfSound;

            float decayTime        = clamp(wallDelay * 5.0f * dryFactor, 0.1f, 6.0f);
            float reflectionsDelay = clamp(wallDelay * 0.5f, 0.005f, 0.05f);
            float lateReverbDelay  = clamp(wallDelay, 0.01f, 0.1f);

            float decayHfRatio     = lerp(0.5f, 1.3f, (1.0f - occlusionPercent) * dryFactor);
            float diffusion        = lerp(0.3f, 1.0f, dryFactor * (1.0f - occlusionPercent));
            float gainHF           = lerp(0.05f, 0.9f, (1.0f - occlusionPercent) * dryFactor);

            float reflectionsGain  = lerp(0.0f, 0.7f, dryFactor);
            float lateReverbGain   = lerp(0.0f, 1.0f, dryFactor);

            float density          = lerp(0.3f, 1.0f, dryFactor);
            float gain             = lerp(0.05f, 0.3f, dryFactor);
            float airAbsorptionHF  = lerp(0.95f, 0.99f, dryFactor);
            float roomRolloff      = 0.4f;

            // Apply to OpenAL effect
            AL11.alSourcef(sourceId, EXTEfx.AL_AUXILIARY_SEND_FILTER_GAIN_AUTO, AL11.AL_FALSE);
            AL11.alSourcef(sourceId, EXTEfx.AL_AUXILIARY_SEND_FILTER_GAINHF_AUTO, AL11.AL_FALSE);
            EXTEfx.alFilterf(sendFilter, EXTEfx.AL_LOWPASS_GAIN, gain);
            EXTEfx.alFilterf(sendFilter, EXTEfx.AL_LOWPASS_GAINHF, 1.0f);
            alEffectf(reverbEffect, AL_EAXREVERB_DENSITY,                density);
            alEffectf(reverbEffect, AL_EAXREVERB_GAIN,                   gain);
            alEffectf(reverbEffect, AL_EAXREVERB_AIR_ABSORPTION_GAINHF,  airAbsorptionHF);
            alEffectf(reverbEffect, AL_EAXREVERB_ROOM_ROLLOFF_FACTOR,    roomRolloff);
            alEffectf(reverbEffect, AL_EAXREVERB_DECAY_TIME,         decayTime);
            alEffectf(reverbEffect, AL_EAXREVERB_DECAY_HFRATIO,      decayHfRatio);
            alEffectf(reverbEffect, AL_EAXREVERB_DIFFUSION,          diffusion);
            alEffectf(reverbEffect, AL_EAXREVERB_GAINHF,             gainHF);
            alEffectf(reverbEffect, AL_EAXREVERB_REFLECTIONS_DELAY,  reflectionsDelay);
            alEffectf(reverbEffect, AL_EAXREVERB_LATE_REVERB_DELAY,  lateReverbDelay);
            alEffectf(reverbEffect, AL_EAXREVERB_REFLECTIONS_GAIN,   reflectionsGain);
            alEffectf(reverbEffect, AL_EAXREVERB_LATE_REVERB_GAIN,   lateReverbGain);
            if (outdoorLeakPercent < 0.95)
                AL11.alSource3i(sourceId, EXTEfx.AL_AUXILIARY_SEND_FILTER, auxFXSlot, 0, sendFilter);        } catch (Exception e) {
        }
    }

    /**
     * Initialize EFX reverb system once
     */

    public void initializeReverb() { // get default context
        if (efxInitialized) cleanupEFXResources();
        try {
            long currentContext = ALC10.alcGetCurrentContext();
            long device = ALC10.alcGetContextsDevice(currentContext);
            initializeReverb(currentContext, device);
            directBlockFilter = EXTEfx.alGenFilters();
            EXTEfx.alFilteri(directBlockFilter, EXTEfx.AL_FILTER_TYPE, EXTEfx.AL_FILTER_LOWPASS);
            EXTEfx.alFilterf(directBlockFilter, EXTEfx.AL_LOWPASS_GAIN, 0.0f);
            EXTEfx.alFilterf(directBlockFilter, EXTEfx.AL_LOWPASS_GAINHF, 0.0f);
        } catch (Exception e) {
            if(Config.getInstance().debug != DebugType.OFF)
                System.err.println("Failed to initialize reverb: " + e.getMessage());
        }
    }
    public void initializeReverb(long currentContext, long currentDevice) {
        if (efxInitialized) cleanupEFXResources(); // restart audio engine ig

        try {
            // Check if EFX is available
            if (!ALC10.alcIsExtensionPresent(currentDevice, "ALC_EXT_EFX")) {
                System.out.println("EFX Extension not available - reverb disabled");
                return;
            }

            // Create auxiliary effect slot
            auxFXSlot = EXTEfx.alGenAuxiliaryEffectSlots();
            EXTEfx.alAuxiliaryEffectSloti(auxFXSlot, EXTEfx.AL_EFFECTSLOT_AUXILIARY_SEND_AUTO, AL11.AL_TRUE);
            logALError("Failed creating aux");

            // Create reverb effect
            reverbEffect = EXTEfx.alGenEffects();
            EXTEfx.alEffecti(reverbEffect, EXTEfx.AL_EFFECT_TYPE, EXTEfx.AL_EFFECT_EAXREVERB);
            logALError("Failed creating reverb effect");

            muffleFilter = EXTEfx.alGenFilters();
            EXTEfx.alFilteri(muffleFilter, EXTEfx.AL_FILTER_TYPE, EXTEfx.AL_FILTER_LOWPASS);
            logALError("Failed creating Muffle Filter");

            // Create send filter
            sendFilter = EXTEfx.alGenFilters();
            EXTEfx.alFilteri(sendFilter, EXTEfx.AL_FILTER_TYPE, EXTEfx.AL_FILTER_LOWPASS);
            logALError("Failed creating Send Filter");

            // Set basic reverb parameters (medium room)
            setBasicReverbParams();

            // Attach effect to slot
            EXTEfx.alAuxiliaryEffectSloti(auxFXSlot, EXTEfx.AL_EFFECTSLOT_EFFECT, reverbEffect);
            logALError("Failed attaching reverb to slot");

            efxInitialized = true;
            System.out.println("Reverb system initialized successfully");

        } catch (Exception e) {
//            System.err.println("Failed to initialize reverb: " + e.getMessage());
        }
    }

    /**
     * Set basic reverb parameters for a medium-sized room
     */
    private void setBasicReverbParams() {
        // Basic medium room reverb settings
        EXTEfx.alEffectf(reverbEffect, EXTEfx.AL_EAXREVERB_DENSITY, 0.5f);
        EXTEfx.alEffectf(reverbEffect, EXTEfx.AL_EAXREVERB_DIFFUSION, 0.8f);
        EXTEfx.alEffectf(reverbEffect, EXTEfx.AL_EAXREVERB_GAIN, 0.3f);
        EXTEfx.alEffectf(reverbEffect, EXTEfx.AL_EAXREVERB_GAINHF, 0.8f);
        EXTEfx.alEffectf(reverbEffect, AL_EAXREVERB_DECAY_TIME, 15f);
        EXTEfx.alEffectf(reverbEffect, AL_EAXREVERB_DECAY_HFRATIO, 0.7f);
        EXTEfx.alEffectf(reverbEffect, EXTEfx.AL_EAXREVERB_REFLECTIONS_GAIN, 0.2f);
        EXTEfx.alEffectf(reverbEffect, EXTEfx.AL_EAXREVERB_LATE_REVERB_GAIN, 0.4f);
        EXTEfx.alEffectf(reverbEffect, AL_EAXREVERB_LATE_REVERB_DELAY, 0.03f);
        EXTEfx.alEffectf(reverbEffect, EXTEfx.AL_EAXREVERB_AIR_ABSORPTION_GAINHF, 0.99f);
        EXTEfx.alEffectf(reverbEffect, EXTEfx.AL_EAXREVERB_ROOM_ROLLOFF_FACTOR, 0.0f);
    }

    public void cleanupEFXResources() {
        if (!efxInitialized) return;

        try {
            System.out.println("Cleaning up EFX resources...");

            // Clear queues and maps
            FXQueue.clear();

            // Delete OpenAL EFX objects if they exist
            if (auxFXSlot != 0) {
                EXTEfx.alDeleteAuxiliaryEffectSlots(auxFXSlot);
                auxFXSlot = 0;
            }

            if (reverbEffect != 0) {
                EXTEfx.alDeleteEffects(reverbEffect);
                reverbEffect = 0;
            }

            if (muffleFilter != 0) {
                EXTEfx.alDeleteFilters(muffleFilter);
                muffleFilter = 0;
            }

            if (sendFilter != 0) {
                EXTEfx.alDeleteFilters(sendFilter);
                sendFilter = 0;
            }

            if (directBlockFilter != 0) {
                EXTEfx.alDeleteFilters(directBlockFilter);
                directBlockFilter = 0;
            }

            if (bandFilter != 0) {
                EXTEfx.alDeleteFilters(bandFilter);
                bandFilter = 0;
            }
            bandFilterFailed = false;

            if (bassSlot != 0) {
                EXTEfx.alDeleteAuxiliaryEffectSlots(bassSlot);
                EXTEfx.alDeleteEffects(bassEffect);
                EXTEfx.alDeleteFilters(bassSendFilter);
            }
            bassSlot = 0;
            bassEffect = 0;
            bassSendFilter = 0;
            bassFailed = false;

            efxInitialized = false;
            System.out.println("EFX resources cleaned up successfully");

        } catch (Exception e) {
            System.err.println("Error cleaning up EFX resources: " + e.getMessage());
            // Reset everything anyway to prevent issues
            auxFXSlot = 0;
            reverbEffect = 0;
            muffleFilter = 0;
            sendFilter = 0;
            efxInitialized = false;
            directBlockFilter = 0;
        }
    }

    /**
    Muffle filter stuff
     **/
    public void applyMuffleToSource(int sourceId, float muffleStrength) {
        try {
            // Clamp muffle strength between 0.0 (no muffling) and 1.0 (maximum muffling)
            muffleStrength = clamp(muffleStrength, 0.0f, 1.0f);

            // Calculate filter parameters based on muffle strength
            float lowpassGain = lerp(1.0f, 0.2f, muffleStrength);     // Overall volume reduction
            float lowpassGainHF = lerp(1.0f, 0.1f, muffleStrength);   // High frequency attenuation

            // Apply low-pass filter (main muffling effect)
            if (!EXTEfx.alIsAuxiliaryEffectSlot(auxFXSlot)) { // smth aint right.
                System.err.println("Muffle Filter isn't defined properly");
                cleanupEFXResources();
                initializeReverb();
                return;
            }

            if (muffleFilter != -1) {
                EXTEfx.alFilterf(muffleFilter, EXTEfx.AL_LOWPASS_GAIN, lowpassGain);
                EXTEfx.alFilterf(muffleFilter, EXTEfx.AL_LOWPASS_GAINHF, lowpassGainHF);
                AL11.alSourcei(sourceId, EXTEfx.AL_DIRECT_FILTER, muffleFilter);
            }

        } catch (Exception e) {
            // Handle errors silently like the original function
        }
    }

    /**
     * Wavefront: sets a sound's filter straight from the physics result.
     * gain is the overall volume factor; gainLF and gainHF are the extra factors for bass
     * (below about 250 Hz) and treble (above about 5 kHz).
     */
    // ------------------------------------------------------------------ Wavefront: only real changes

    /**
     * What each audio source was last given (direct filter, bass send, reverb send). Every playing
     * sound was given all three again every tick, changed or not, and each time the audio library
     * works the source out afresh. With Directional Audio on that means working out again how the
     * sound reaches each ear, for every sound, twenty times a second: with rain and anything else
     * playing, more than the audio could keep up with (heard as audio lagging and stuttering).
     * Now only real changes are passed on. Game thread only.
     */
    private final java.util.Map<Integer, float[]> sentDirect = new java.util.HashMap<>();
    private final java.util.Map<Integer, Float> sentBass = new java.util.HashMap<>();
    private final java.util.Map<Integer, float[]> sentReverb = new java.util.HashMap<>();

    private static boolean same(float a, float b) {
        return Math.abs(a - b) <= 0.001f + 0.005f * Math.abs(b);
    }

    /**
     * Called when an audio source is handed to a new sound: forgets what it was given. For a sound
     * the mod does not work on (a menu click, a blacklisted sound), also takes off the filter and
     * extra bass a sound of the mod's left on that source, which the source would otherwise keep.
     */
    public void sourceHandedOut(int sourceId, boolean ours) {
        sentDirect.remove(sourceId);
        sentBass.remove(sourceId);
        sentReverb.remove(sourceId);
        if (ours) return;
        try {
            AL11.alSourcei(sourceId, EXTEfx.AL_DIRECT_FILTER, EXTEfx.AL_FILTER_NULL);
            AL11.alSource3i(sourceId, EXTEfx.AL_AUXILIARY_SEND_FILTER, EXTEfx.AL_EFFECTSLOT_NULL, 1, EXTEfx.AL_FILTER_NULL);
            AL11.alGetError();
        } catch (Exception e) {
            // nothing to take off
        }
    }

    public void applyBandGainsToSource(int sourceId, float gain, float gainLF, float gainHF) {
        float[] before = sentDirect.get(sourceId);
        if (before != null && same(before[0], gain) && same(before[1], gainLF) && same(before[2], gainHF)) {
            wavefront.mc.AudioUpdates.skipped.incrementAndGet();
            return;
        }
        wavefront.mc.AudioUpdates.passed.incrementAndGet();
        sentDirect.put(sourceId, new float[]{gain, gainLF, gainHF});
        try {
            if (!EXTEfx.alIsAuxiliaryEffectSlot(auxFXSlot)) {
                cleanupEFXResources();
                initializeReverb();
                return;
            }
            if (gainLF < 0.999f && bandFilter == 0 && !bandFilterFailed) {
                AL11.alGetError();
                int created = EXTEfx.alGenFilters();
                EXTEfx.alFilteri(created, EXTEfx.AL_FILTER_TYPE, EXTEfx.AL_FILTER_BANDPASS);
                if (AL11.alGetError() == AL11.AL_NO_ERROR) bandFilter = created;
                else bandFilterFailed = true; // this audio device has no band-pass filter: bass cuts are skipped
            }
            if (gainLF < 0.999f && bandFilter != 0) {
                EXTEfx.alFilterf(bandFilter, EXTEfx.AL_BANDPASS_GAIN, clamp(gain, 0.0f, 1.0f));
                EXTEfx.alFilterf(bandFilter, EXTEfx.AL_BANDPASS_GAINLF, clamp(gainLF, 0.0f, 1.0f));
                EXTEfx.alFilterf(bandFilter, EXTEfx.AL_BANDPASS_GAINHF, clamp(gainHF, 0.0f, 1.0f));
                AL11.alSourcei(sourceId, EXTEfx.AL_DIRECT_FILTER, bandFilter);
                return;
            }
            EXTEfx.alFilterf(muffleFilter, EXTEfx.AL_LOWPASS_GAIN, clamp(gain, 0.0f, 1.0f));
            EXTEfx.alFilterf(muffleFilter, EXTEfx.AL_LOWPASS_GAINHF, clamp(gainHF, 0.0f, 1.0f));
            AL11.alSourcei(sourceId, EXTEfx.AL_DIRECT_FILTER, muffleFilter);
        } catch (Exception e) {
            // Same as applyMuffleToSource: a failed filter update must never interrupt audio.
        }
    }

    /**
     * Wavefront: adds extra bass to a sound through the bass channel. The main filter can only
     * make bass quieter than the rest of a sound; this is for when it should be louder.
     * @param send how much bass to add, as a factor of the sound's unblocked loudness (0 = none)
     */
    public void applyBassSendToSource(int sourceId, float send) {
        try {
            if (bassSlot != 0 && !EXTEfx.alIsAuxiliaryEffectSlot(bassSlot)) {
                // The audio device was restarted: the old channel is gone with it.
                bassSlot = 0;
                bassEffect = 0;
                bassSendFilter = 0;
                bassFailed = false;
            }
            if (bassFailed) return;
            if (bassSlot == 0) {
                if (send <= 0.001f) return;
                createBassChannel();
                if (bassSlot == 0) return;
            }
            if (send <= 0.001f) {
                Float was = sentBass.put(sourceId, 0f);
                if (was != null && was == 0f) return;
                AL11.alSource3i(sourceId, EXTEfx.AL_AUXILIARY_SEND_FILTER, EXTEfx.AL_EFFECTSLOT_NULL, 1, EXTEfx.AL_FILTER_NULL);
                return;
            }
            send *= distanceFallOff(sourceId);
            Float was = sentBass.get(sourceId);
            if (was != null && same(was, send)) {
                wavefront.mc.AudioUpdates.skipped.incrementAndGet();
                return;
            }
            wavefront.mc.AudioUpdates.passed.incrementAndGet();
            sentBass.put(sourceId, send);
            EXTEfx.alFilterf(bassSendFilter, EXTEfx.AL_LOWPASS_GAIN, clamp(send / (BASS_LIFT * BASS_SLOT_GAIN), 0.0f, 1.0f));
            EXTEfx.alFilterf(bassSendFilter, EXTEfx.AL_LOWPASS_GAINHF, 0.0f);
            AL11.alSource3i(sourceId, EXTEfx.AL_AUXILIARY_SEND_FILTER, bassSlot, 1, bassSendFilter);
        } catch (Exception e) {
            // A failed update must never interrupt audio.
        }
    }

    /**
     * How much OpenAL's own fall-off with distance is taking off this sound right now (1 = nothing).
     * OpenAL applies that fall-off to the sound itself but not to what it sends to an effect, so
     * the bass channel has to apply it. Sounds whose loudness the mod sets itself report 1.
     */
    private static float distanceFallOff(int sourceId) {
        float max = AL11.alGetSourcef(sourceId, AL11.AL_MAX_DISTANCE);
        float reference = AL11.alGetSourcef(sourceId, AL11.AL_REFERENCE_DISTANCE);
        if (!(max < 1.0e6f) || max <= reference) return 1.0f; // no fall-off set on this sound
        float[] x = new float[1], y = new float[1], z = new float[1];
        AL11.alGetSource3f(sourceId, AL11.AL_POSITION, x, y, z);
        float dx = x[0], dy = y[0], dz = z[0];
        if (AL11.alGetSourcei(sourceId, AL11.AL_SOURCE_RELATIVE) != AL11.AL_TRUE) {
            AL11.alGetListener3f(AL11.AL_POSITION, x, y, z);
            dx -= x[0];
            dy -= y[0];
            dz -= z[0];
        }
        float distance = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        float rolloff = AL11.alGetSourcef(sourceId, AL11.AL_ROLLOFF_FACTOR);
        return clamp(1.0f - rolloff * (distance - reference) / (max - reference), 0.0f, 1.0f);
    }

    /**
     * Sets up the bass channel: an equaliser that lifts everything below about 200 Hz and cuts
     * the rest. Reverb uses the first effect send of each sound; this uses the second. An audio
     * device with only one send per sound goes without, and bass stays capped as before.
     */
    private void createBassChannel() {
        long device = ALC10.alcGetContextsDevice(ALC10.alcGetCurrentContext());
        if (ALC10.alcGetInteger(device, EXTEfx.ALC_MAX_AUXILIARY_SENDS) < 2) {
            bassFailed = true;
            return;
        }
        AL11.alGetError();
        int slot = EXTEfx.alGenAuxiliaryEffectSlots();
        int effect = EXTEfx.alGenEffects();
        int filter = EXTEfx.alGenFilters();
        EXTEfx.alEffecti(effect, EXTEfx.AL_EFFECT_TYPE, EXTEfx.AL_EFFECT_EQUALIZER);
        EXTEfx.alEffectf(effect, EXTEfx.AL_EQUALIZER_LOW_GAIN, BASS_LIFT);
        EXTEfx.alEffectf(effect, EXTEfx.AL_EQUALIZER_LOW_CUTOFF, 200.0f);
        EXTEfx.alEffectf(effect, EXTEfx.AL_EQUALIZER_MID1_GAIN, 0.126f);
        EXTEfx.alEffectf(effect, EXTEfx.AL_EQUALIZER_MID1_CENTER, 500.0f);
        EXTEfx.alEffectf(effect, EXTEfx.AL_EQUALIZER_MID1_WIDTH, 1.0f);
        EXTEfx.alEffectf(effect, EXTEfx.AL_EQUALIZER_MID2_GAIN, 0.126f);
        EXTEfx.alEffectf(effect, EXTEfx.AL_EQUALIZER_MID2_CENTER, 2000.0f);
        EXTEfx.alEffectf(effect, EXTEfx.AL_EQUALIZER_MID2_WIDTH, 1.0f);
        EXTEfx.alEffectf(effect, EXTEfx.AL_EQUALIZER_HIGH_GAIN, 0.126f);
        EXTEfx.alEffectf(effect, EXTEfx.AL_EQUALIZER_HIGH_CUTOFF, 4000.0f);
        EXTEfx.alAuxiliaryEffectSloti(slot, EXTEfx.AL_EFFECTSLOT_EFFECT, effect);
        EXTEfx.alAuxiliaryEffectSlotf(slot, EXTEfx.AL_EFFECTSLOT_GAIN, BASS_SLOT_GAIN);
        EXTEfx.alFilteri(filter, EXTEfx.AL_FILTER_TYPE, EXTEfx.AL_FILTER_LOWPASS);
        if (AL11.alGetError() != AL11.AL_NO_ERROR) {
            // This audio device has no equaliser effect: go without the bass channel.
            EXTEfx.alDeleteAuxiliaryEffectSlots(slot);
            EXTEfx.alDeleteEffects(effect);
            EXTEfx.alDeleteFilters(filter);
            AL11.alGetError();
            bassFailed = true;
            return;
        }
        bassSlot = slot;
        bassEffect = effect;
        bassSendFilter = filter;
    }

    private static float clamp(float a, float b, float c) {
        return Math.min(Math.max(a,b),c);
    }

    public static void logALError(String errorMessage) {
        int error = AL11.alGetError();

        if (error == AL11.AL_NO_ERROR) {
            return;
        }

        String errorName = switch (error) {
            case AL11.AL_INVALID_NAME -> "AL_INVALID_NAME";
            case AL11.AL_INVALID_ENUM -> "AL_INVALID_ENUM";
            case AL11.AL_INVALID_VALUE -> "AL_INVALID_VALUE";
            case AL11.AL_INVALID_OPERATION -> "AL_INVALID_OPERATION";
            case AL11.AL_OUT_OF_MEMORY -> "AL_OUT_OF_MEMORY";
            default -> Integer.toString(error);
        };

        WavefrontMod.DEBUG_LOGGER.error("{}: OpenAL error {}", errorMessage, errorName);
    }
}
