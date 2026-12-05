package com.redsmods.wavefront.integration;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import com.redsmods.wavefront.OpenALEffectsHandler;
import com.redsmods.wavefront.config.Config;
import de.maxhenkel.voicechat.api.*;
import de.maxhenkel.voicechat.api.audiochannel.ClientLocationalAudioChannel;
import de.maxhenkel.voicechat.api.events.*;
import lombok.Getter;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.openal.EXTEfx;

import static com.redsmods.wavefront.RaycastingHelper.countBlocksBetween;

@ForgeVoicechatPlugin
public class SVC implements VoicechatPlugin {

    private final Map<UUID, VoiceChannelData> audioChannels;
    private final OpenALEffectsHandler fxHandler = new OpenALEffectsHandler();

    public static String OWN_VOICE_CATEGORY = "own_voice";
    private static final UUID OWN_VOICE_ID = UUID.randomUUID();
    private ClientLocationalAudioChannel locationalAudioChannel;
    private VoicechatClientApi clientApi;

    public SVC() {
        audioChannels = new HashMap<>();
    }

    @Override
    public String getPluginId() {
        return "wavefront";
    }

    @Override
    public void initialize(VoicechatApi api) {
        System.out.println("Initializing Wavefront voice chat integration");
        audioChannels.clear();
//        fxHandler = new OpenALEffectsHandler();
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        // On a dedicated server running Wavefront there is no sound to work on, and its players
        // may not have Wavefront: nothing is added there.
        if (!com.redsmods.wavefront.WavefrontMod.CLIENT) return;
        // This is the key event - it gives us direct access to the OpenAL source
        registration.registerEvent(OpenALSoundEvent.class, this::onOpenALSound);
        registration.registerEvent(ClientVoicechatConnectionEvent.class, this::onConnection);
        registration.registerEvent(CreateOpenALContextEvent.class, this::onCreateALContext);
        registration.registerEvent(ClientSoundEvent.class, this::onClientSound);
        registration.registerEvent(VoicechatServerStartedEvent.class, this::onServerStarted);
    }

    private void onServerStarted(VoicechatServerStartedEvent event) {
        var ownVoice = event.getVoicechat().volumeCategoryBuilder()
                .setId(OWN_VOICE_CATEGORY)
                .setName("Own voice")
                .setNameTranslationKey("category.wavefront.own_voice")
                .setDescription("The volume of your own voice")
                .setDescriptionTranslationKey("category.wavefront.own_voice.description")
                .build();
        event.getVoicechat().registerVolumeCategory(ownVoice);
    }

    private void onCreateALContext(CreateOpenALContextEvent event) {
        // Initialize your OpenAL effects when the context is created
        System.out.println("Initializing OpenAL effects for voice chat");
        // Your OpenAL initialization code here
        long context = event.getContext();
        long device = event.getDevice();
        fxHandler.initializeReverb(context,device);
        System.out.println("succ init openal yipee");
    }

    private void onConnection(ClientVoicechatConnectionEvent event) {
        audioChannels.values().removeIf(VoiceChannelData::canBeRemoved);

        if (event.isConnected()) {  // ← check if this method exists; if not, null-check getVoicechat()
            clientApi = event.getVoicechat();
            locationalAudioChannel = clientApi.createLocationalAudioChannel(
                    OWN_VOICE_ID,
                    clientApi.createPosition(0D, 0D, 0D)
            );
            // Set a very short distance so falloff is minimal near the player
            locationalAudioChannel.setDistance(1f);
        } else {
            clientApi = null;
            locationalAudioChannel = null;
        }
    }

    private void onOpenALSound(OpenALSoundEvent event) {
        int openALSource = event.getSource();
        Position position = event.getPosition();
        UUID channelId = event.getChannelId();

        if (channelId == null) {
            return;
        }

        boolean isOwnVoice = OWN_VOICE_ID.equals(channelId);

        if (isOwnVoice) {
            // Apply reverb to own voice but skip occlusion/positional effects
            org.lwjgl.openal.AL10.alSourcei(openALSource,
                    EXTEfx.AL_DIRECT_FILTER, fxHandler.getDirectBlockFilter());
            if (Config.getInstance().voicechatReverbSelf) {
                fxHandler.applyReverbToSource(openALSource);
                org.lwjgl.openal.AL10.alSourcef(openALSource, org.lwjgl.openal.AL10.AL_GAIN, 0.0f);
            }
            return;
        }

        if (position == null) {
            return;
        }

        VoiceChannelData channelData = audioChannels.computeIfAbsent(channelId, VoiceChannelData::new);
        Vec3 sourcePos = new Vec3(position.getX(), position.getY(), position.getZ());
        channelData.updateSound(openALSource, sourcePos, event.getCategory());
        applyVoiceDoppler(openALSource, sourcePos, channelData);
        applySoundPhysicsEffects(openALSource, sourcePos, channelData);
    }

    /**
     * Wavefront: Doppler shift for a voice. Voice chat has its own audio set-up, apart from the
     * game's, so the game's Doppler never reaches it. The shift is worked out here and set as
     * the voice's pitch, eased off when the voice waiting to be played is running low.
     */
    private void applyVoiceDoppler(int openALSource, Vec3 sourcePos, VoiceChannelData data) {
        try {
            Config cfg = Config.getInstance();
            Minecraft mc = Minecraft.getInstance();
            double target = 1.0;
            if (cfg.voicechatDoppler && mc.player != null) {
                double[] speakerVelocity = data.motion.update(sourcePos.x, sourcePos.y, sourcePos.z, System.nanoTime());
                Vec3 ear = mc.player.getEyePosition();
                double shift = wavefront.acoustics.VoiceDoppler.pitch(new double[]{ear.x, ear.y, ear.z},
                        new double[]{sourcePos.x, sourcePos.y, sourcePos.z}, wavefront.mc.Doppler.listenerVelocity(), speakerVelocity,
                        wavefront.mc.Doppler.speedOfSound(), cfg.dopplerStrength);
                int waiting = org.lwjgl.openal.AL10.alGetSourcei(openALSource, org.lwjgl.openal.AL10.AL_BUFFERS_QUEUED)
                        - org.lwjgl.openal.AL10.alGetSourcei(openALSource, org.lwjgl.openal.AL10.AL_BUFFERS_PROCESSED);
                target = wavefront.acoustics.VoiceDoppler.guarded(shift, waiting);
            }
            // Glide, so the pitch does not move in steps.
            data.pitch += (target - data.pitch) * 0.15;
            if (target == 1.0 && Math.abs(data.pitch - 1.0) < 0.0005) data.pitch = 1.0;
            if (data.pitch != data.sentPitch || openALSource != data.pitchSource) {
                org.lwjgl.openal.AL10.alSourcef(openALSource, org.lwjgl.openal.AL10.AL_PITCH, (float) data.pitch);
                data.sentPitch = data.pitch;
                data.pitchSource = openALSource;
            }
        } catch (Throwable ignored) {
            // a failed update must never interrupt a voice
        }
    }

    private void applySoundPhysicsEffects(int openALSource, Vec3 sourcePos, VoiceChannelData channelData) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            return;
        }

        Vec3 listenerPos = mc.player.getEyePosition();

        if (Config.getInstance().wavePhysics) {
            // Wavefront mode: voices get the same walls-and-bending treatment as game sounds.
            // Voice packets arrive about 50 times a second, so reuse each result for a quarter second.
            long now = System.currentTimeMillis();
            if (channelData.solved == null || now - channelData.solvedAt > 250) {
                channelData.solved = wavefront.mc.AcousticSolver.solve(mc.level, mc.player, listenerPos, sourcePos);
                channelData.solvedAt = now;
                channelData.facing = null;
                if (Config.getInstance().sourceFacing) {
                    // A player's voice channel carries their own id: their head says which way they face.
                    net.minecraft.world.entity.player.Player speaker = mc.level.getPlayerByUUID(channelData.getChannelId());
                    if (speaker != null) channelData.facing = wavefront.mc.SourceFacing.factors(wavefront.mc.SourceFacing.facing(speaker), sourcePos, listenerPos);
                }
                // Voices carry about three times as far as most sounds, hence the volume of 3.
                if (wavefront.mc.SoundDots.on()) wavefront.mc.SoundDots.emit(mc.level, mc.player, listenerPos, sourcePos, "VOICE", 3f, channelData.solved, true);
            }
            try {
                if (Config.getInstance().voicechatReverb) fxHandler.applyReverbToSource(openALSource);
                if (Config.getInstance().voicechatMuffle) {
                    float gain = Config.getInstance().voicechatMuffleVolume ? channelData.solved.gain : 1f;
                    float lf = channelData.solved.gainLF, hf = channelData.solved.gainHF;
                    double[] facing = channelData.facing;
                    if (facing != null) {
                        gain *= (float) facing[0];
                        lf = Math.min(1f, lf * (float) facing[1]);
                        hf = Math.min(1f, hf * (float) facing[2]);
                    }
                    fxHandler.applyBandGainsToSource(openALSource, gain, lf, hf);
                    // A voice behind a wall keeps more of its low notes than the filter alone can give.
                    fxHandler.applyBassSendToSource(openALSource, Config.getInstance().voicechatMuffleVolume ? channelData.solved.bassSend : 0f);
                }
            } catch (Exception e) {
                System.err.println("Failed to apply OpenAL effects: " + e.getMessage());
            }
            return;
        }

        // Calculate occlusion
        float occlusion = (float) Math.pow(Config.getInstance().permeationAbsorption,countBlocksBetween(mc.level, listenerPos, sourcePos,mc.player));

        // Apply your OpenAL effects using the source ID
        applyOpenALEffects(openALSource, 1-occlusion);
    }

    private void applyOpenALEffects(int openALSource, float occlusion) {
        try {
            if(Config.getInstance().voicechatReverb)  fxHandler.applyReverbToSource(openALSource);
            if(Config.getInstance().voicechatMuffle)  fxHandler.applyMuffleToSource(openALSource, occlusion);

//            System.out.println("Applying effects to OpenAL source: " + openALSource +
//                    ", occlusion: " + String.format("%.2f", occlusion));
            if(Config.getInstance().voicechatMuffleVolume) {
                float volumeMultiplier = 1-occlusion;
                volumeMultiplier = Math.max(0.0f, Math.min(1.0f, volumeMultiplier));
                org.lwjgl.openal.AL10.alSourcef(openALSource, org.lwjgl.openal.AL10.AL_GAIN, volumeMultiplier);
            }

        } catch (Exception e) {
            System.err.println("Failed to apply OpenAL effects: " + e.getMessage());
            e.printStackTrace();
        }
    }

    private void onClientSound(ClientSoundEvent event) {
        if (!Config.getInstance().voicechatReverbSelf) return;
        if (locationalAudioChannel == null) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        Vec3 eye = mc.player.getEyePosition();
        Vec3 fwd = mc.player.getLookAngle().scale(0.5);
        Vec3 pos = eye.add(fwd);

        locationalAudioChannel.setLocation(event.getVoicechat().createPosition(pos.x, pos.y, pos.z));
        locationalAudioChannel.setCategory(OWN_VOICE_CATEGORY);
        locationalAudioChannel.play(event.getRawAudio());
    }

    // Data classes
    public static class VoiceChannelData {
        @Getter
        private final UUID channelId;
        @Getter
        private int lastSource = -1;
        @Getter
        private Vec3 lastPosition;
        @Getter
        private String lastCategory;
        private long lastUpdateTime;
        // Wavefront: the most recent physics result for this speaker, and when it was worked out.
        wavefront.mc.AcousticSolver.Solved solved;
        long solvedAt;
        // Wavefront: how the speaker's facing changes their voice for the listener {volume, bass, treble}, or null.
        double[] facing;
        // Wavefront: this speaker's movement, and the pitch their voice is being played at.
        final wavefront.acoustics.VoiceDoppler.Tracker motion = new wavefront.acoustics.VoiceDoppler.Tracker();
        double pitch = 1.0, sentPitch = 1.0;
        int pitchSource = -1;

        public VoiceChannelData(UUID channelId) {
            this.channelId = channelId;
            this.lastUpdateTime = System.currentTimeMillis();
        }

        public void updateSound(int source, Vec3 position, String category) {
            this.lastSource = source;
            this.lastPosition = position;
            this.lastCategory = category;
            this.lastUpdateTime = System.currentTimeMillis();
        }

        public boolean canBeRemoved() {
            // Remove if not updated for 5 seconds
            return System.currentTimeMillis() - lastUpdateTime > 5000;
        }
    }
}
