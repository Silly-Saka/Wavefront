package com.redsmods.wavefront.wrappers;

import com.redsmods.wavefront.RaycastingHelper;
import com.redsmods.wavefront.config.Config;
import lombok.Getter;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.openal.AL10;

import static com.redsmods.wavefront.RaycastingHelper.fxHandler;
import static org.joml.Math.lerp;

public class RedPermeatedSoundInstance extends RedTickableInstance {
    @Getter float permeationIndex;
    int tickCount = 0;
    private int id;
    private boolean sourceSet = false;
    private float targetMuffle;
    // Wavefront physics mode: the filter is driven by these instead of permeationIndex.
    private boolean bandMode = false;
    private float gain = 1f, gainLF = 1f, gainHF = 1f;
    private float targetGain = 1f, targetGainLF = 1f, targetGainHF = 1f;
    /** Wavefront: extra bass on the bass channel, where it is now, where it is heading, and what OpenAL was last told. */
    private float bassSend = 0f, targetBassSend = 0f, sentBassSend = 0f;
    /** Wavefront: seconds the sound takes to reach the listener, and the device-clock time it should start at (0 = unset). */
    @Getter @lombok.Setter private float delaySeconds = 0f;
    @Getter @lombok.Setter private long startNanos = 0L;
    /** Wavefront: when the game made the sound this stands in for, on the sound clock (0 = not known). See SoundRhythm. */
    @Getter @lombok.Setter private long madeAtNanos = 0L;
    private boolean movingLastTick = false;
    /** Wavefront: for the subtitle. How loud the sound is to the listener (0 to 1), and whether walls clearly dulled it. */
    @Getter private volatile float subtitleHeard = 1f;
    @Getter private volatile boolean subtitleMuffled = false;
    /** Wavefront: true for an echo copy. It is steered by the sound it repeats, never solved on its own. */
    @Getter @lombok.Setter private boolean fixedEcho = false;
    /** Wavefront: for an echo copy, the point on the surface the sound bounces off. */
    @lombok.Setter private volatile Vec3 echoBounce = null;
    /** Wavefront: for an echo copy, how fast the mirror image of the sound source moves, in blocks per second. */
    @lombok.Setter private volatile Vec3 echoVelocity = Vec3.ZERO;
    private boolean echoMovingLastTick = false;
    /** Wavefront: for an echo that joins a sound already playing: that sound's OpenAL source, and how far behind it to start. */
    @Getter @lombok.Setter private int followSource = -1;
    @Getter @lombok.Setter private float followLag = 0f;
    /** Wavefront: an echo copy that can be started again later gives its channel back after 5 silent seconds. */
    @lombok.Setter private boolean retireWhenSilent = false;
    private int silentTicks = 0;
    /** Wavefront: where the sound is heard from when that differs from where it is (listener under water). */
    private double heardX, heardY, heardZ;
    private boolean heardShifted = false;
    /** Wavefront: a bass-only copy made for the blast wave. Nothing of it is heard directly, and it gets no reverb. */
    @Getter @lombok.Setter private boolean blastCopy = false;
    /** Wavefront: for rain with Directional Audio on, which ready-made left-right copy it plays (see FlatRain); -1 for none. */
    @Getter @lombok.Setter private int flatPlace = -1;
    /** Wavefront: for an echo copy, which of the six block directions its surface lies in. */
    @Getter @lombok.Setter private int echoDirection = -1;
    /** Wavefront: the echo copies of this sound, kept so they can follow it and stop with it. */
    @Getter private final java.util.List<RedPermeatedSoundInstance> echoCopies = new java.util.concurrent.CopyOnWriteArrayList<>();
    private boolean originalStopped = false, echoStopped = false;
    /**
     * Wavefront: true for a sound that keeps what it was worked out to be when it started, and
     * is not looked at again as the listener moves. Used for rain: each drop is over in a second,
     * and the rain as a whole follows the listener through the new drops.
     */
    @Getter @lombok.Setter private boolean keepFirstResult = false;
    /**
     * Wavefront: how big the sound's source is, in blocks (0 = a point). A point source beside
     * the listener is heard in one ear only; a bigger one spreads round the head as it should.
     * Used for weather: a rain sound stands for the rain over the area around it, and thunder
     * comes from the whole length of the bolt.
     */
    @Getter @lombok.Setter private float spread = 0f;
    /** Wavefront: when this was made (System.nanoTime), for clearing away sounds that never played. */
    @Getter private final long createdNanos = System.nanoTime();
    private int stopCountdown = -1;

    public RedPermeatedSoundInstance(Sound sound, SoundSource category, Vec3 position, float volume, float pitch, SoundInstance wrapped, float permeationIndex, float attenuationMultiplier) {
        super(sound, category,position, volume, pitch, wrapped, attenuationMultiplier);
        this.permeationIndex = permeationIndex;
        this.targetMuffle = permeationIndex;
        super.updatePos();
        super.updateVolume();
        updateMuffle();
        updateHeardPosition();
    }

    /**
     * Wavefront: works out where this sound is heard from. Normally that is where it is; with
     * the listener under water it is moved towards the middle, because left and right are hard
     * to tell apart there.
     */
    private void updateHeardPosition() {
        double[] heard = wavefront.mc.ListenerState.heardFrom(super.getX(), super.getY(), super.getZ());
        if (heard != null) {
            heardX = heard[0];
            heardY = heard[1];
            heardZ = heard[2];
        }
        heardShifted = heard != null;
    }

    @Override
    public double getX() {
        return heardShifted ? heardX : super.getX();
    }

    @Override
    public double getY() {
        return heardShifted ? heardY : super.getY();
    }

    @Override
    public double getZ() {
        return heardShifted ? heardZ : super.getZ();
    }

    public void setPermeationIndex(float permeationIndex) {
        if (super.isStopped()) return;
        this.bandMode = false; // classic mode took over (Sound Physics was switched off mid-sound)
        this.targetMuffle = permeationIndex;
    }

    @Override
    public void tick() {
        if (fixedEcho) {
            tickEcho();
            return;
        }
        super.updateWrapped();
        tickCount++;
        if (super.isStopped() || Config.getInstance().updateTicks() == 0) return; // DONE or ticking sounds is off
        if (tickCount % Config.getInstance().updateTicks() == 0 && !keepFirstResult) { // only update once every .1 second
            if (!RaycastingHelper.permeatedTickQueue.contains(this))
                RaycastingHelper.permeatedTickQueue.add(this);
        }
        super.updatePos();
        super.updateVolume();
        super.updatePitch();
        updateMuffle();
        updateDopplerVelocity();
        updateHeardPosition();
        wavefront.mc.Subtitles.moving(this);
    }

    /** Wavefront: for a short sound, how fast whoever made it was moving, in blocks per second. */
    public void setMakerVelocity(Vec3 velocity) {
        if (velocity != null) this.sourceVelocity = velocity;
    }

    /** Wavefront: what the subtitle should know about this sound. */
    public void setSubtitleLook(float heard, boolean muffled) {
        this.subtitleHeard = heard;
        this.subtitleMuffled = muffled;
    }

    /** Wavefront: keeps OpenAL informed of the real source's speed so it can shift the pitch. */
    private void updateDopplerVelocity() {
        if (!sourceSet || !AL10.alIsSource(id)) return;
        boolean moving = sourceVelocity.lengthSqr() > 1.0e-6;
        if (moving || movingLastTick) {
            wavefront.mc.Doppler.setSourceVelocity(id, sourceVelocity.x, sourceVelocity.y, sourceVelocity.z);
        }
        movingLastTick = moving;
    }

    /**
     * Wavefront: switches this sound to physics mode and sets where its filter should head.
     * @param snap true to jump straight to the values (new sounds), false to glide (playing sounds)
     */
    public void setBandGains(float newGain, float newGainLF, float newGainHF, boolean snap) {
        bandMode = true;
        targetGain = clamp(newGain, 0f, 1f);
        targetGainLF = clamp(newGainLF, 0f, 1f);
        targetGainHF = clamp(newGainHF, 0f, 1f);
        if (snap) {
            gain = targetGain;
            gainLF = targetGainLF;
            gainHF = targetGainHF;
        }
    }

    /**
     * Wavefront: sets how much extra bass this sound gets on the bass channel.
     * @param snap true to jump straight to the value (new sounds), false to glide (playing sounds)
     */
    public void setBassSend(float newSend, boolean snap) {
        targetBassSend = Math.max(0f, newSend);
        if (snap) bassSend = targetBassSend;
    }

    /** Pushes the current filter settings to OpenAL, in whichever mode this sound uses. */
    public void applyFilter() {
        if (!sourceSet || !AL10.alIsSource(id)) return;
        if (bandMode) {
            fxHandler.applyBandGainsToSource(id, gain, gainLF, gainHF);
            // Sent again every tick while there is any: its fall-off with distance has to follow the listener.
            float wanted = fixedEcho && !blastCopy ? 0f : bassSend;
            if (wanted > 0.001f || sentBassSend > 0.001f) {
                fxHandler.applyBassSendToSource(id, wanted);
                sentBassSend = wanted;
            }
        } else {
            fxHandler.applyMuffleToSource(id, 1 - permeationIndex);
        }
    }

    /**
     * Wavefront: one tick of an echo copy. It stays a fixed short distance from the listener in
     * the direction of its bounce point, so walking about does not swing it round, and when its
     * sound stops it carries on for as long as the echo takes to arrive, then stops.
     */
    private void tickEcho() {
        if (!originalStopped && wrappedSound() instanceof net.minecraft.client.resources.sounds.TickableSoundInstance source && source.isStopped()) {
            originalStopped = true;
        }
        if (originalStopped && !echoStopped) {
            if (stopCountdown < 0) stopCountdown = Math.max(1, Math.round(delaySeconds * 20f));
            if (--stopCountdown <= 0) echoStopped = true;
        }
        Vec3 bounce = echoBounce;
        var listener = net.minecraft.client.Minecraft.getInstance().player;
        if (bounce != null && listener != null) {
            setTargetPosition(wavefront.mc.AcousticSolver.echoPlacementFor(listener.getEyePosition(), bounce));
        }
        super.updatePos();
        super.updateVolume();
        super.updatePitch();
        updateMuffle();
        updateHeardPosition();
        if (retireWhenSilent && targetGain <= 0f && gain <= 0.002f) {
            if (++silentTicks > 100) echoStopped = true;
        } else {
            silentTicks = 0;
        }

        // An echo comes from the mirror image of the source, which moves when the source does.
        // Telling OpenAL its speed gives the echo its own, correct Doppler shift.
        Vec3 velocity = echoVelocity;
        boolean moving = velocity.lengthSqr() > 1.0e-6;
        if ((moving || echoMovingLastTick) && sourceSet && AL10.alIsSource(id)) {
            wavefront.mc.Doppler.setSourceVelocity(id, velocity.x, velocity.y, velocity.z);
        }
        echoMovingLastTick = moving;
    }

    /** Wavefront: this sound's OpenAL source, or -1 if it has not been given one yet. */
    public int alSource() {
        return sourceSet ? id : -1;
    }

    /** Wavefront: the sound the game made, that this one plays in its place. */
    public SoundInstance originalSound() {
        return wrappedSound();
    }

    /** Wavefront: a second copy of this sound, to be used as one of its echoes. */
    public RedPermeatedSoundInstance newEchoCopy(Vec3 position, float volume) {
        RedPermeatedSoundInstance copy = new RedPermeatedSoundInstance(getSound(), getSource(),
                position, volume, getPitch(), wrappedSound(), 1f, 1f);
        copy.setFixedEcho(true);
        copy.setMadeAtNanos(madeAtNanos);
        return copy;
    }

    /** Wavefront: tells an echo copy that the sound it repeats has been stopped. */
    public void originalStopped() {
        originalStopped = true;
    }

    /** Wavefront: passes a stop on to this sound's echoes. */
    public void stopEchoes() {
        for (RedPermeatedSoundInstance copy : echoCopies) copy.originalStopped();
    }

    @Override
    public boolean isStopped() {
        return fixedEcho ? echoStopped : super.isStopped();
    }

    public void updateMuffle() {
        if (bandMode) {
            // Glide part of the way each tick so walking past a corner fades smoothly. The glide
            // is in decibels, so it takes as long either way: going by plain loudness, a sound
            // coming out from behind something jumped most of the way back in a single tick.
            gain = glideDb(gain, targetGain);
            gainLF = glideDb(gainLF, targetGainLF);
            gainHF = glideDb(gainHF, targetGainHF);
            bassSend += (targetBassSend - bassSend) * 0.35f;
            if (Math.abs(targetBassSend - bassSend) < 0.002f) bassSend = targetBassSend;
            applyFilter();
            return;
        }

        // Calculate the difference between current and target volume
        float deltaVolume = targetMuffle - permeationIndex;
        float maxVolumeChange = Math.max(Math.abs(deltaVolume / Config.getInstance().updateTicks()),0.3f); // yay magic number

        // If we're already at the target or very close, set volume directly
        if (Math.abs(deltaVolume) <= 0.001f || Math.abs(deltaVolume) > maxVolumeChange * Config.getInstance().updateTicks()) {
            permeationIndex = targetMuffle;
            if (sourceSet && AL10.alIsSource(id))
                fxHandler.applyMuffleToSource(id,1-permeationIndex);
            return;
        }

        // Calculate how much we can change this tick
        float volumeChange = Math.min(maxVolumeChange, Math.abs(deltaVolume));

        // Apply the change in the correct direction
        if (deltaVolume > 0) {
            permeationIndex += volumeChange;
        } else {
            permeationIndex -= volumeChange;
        }

        if (sourceSet && AL10.alIsSource(id))
            fxHandler.applyMuffleToSource(id,1-permeationIndex);
    }

    /** Wavefront: anything at or below this (-60 dB) counts as silent for the glide. */
    private static final float GLIDE_FLOOR = 0.001f;
    /** Wavefront: the part of the way, in decibels, a filter setting goes towards its target each tick. */
    private static final float GLIDE_PART = 0.35f;

    /** Wavefront: one tick's move of a filter setting towards its target, in decibels. */
    private static float glideDb(float now, float target) {
        if (now == target) return target;
        float from = Math.max(now, GLIDE_FLOOR), to = Math.max(target, GLIDE_FLOOR);
        double fromDb = 20.0 * Math.log10(from), toDb = 20.0 * Math.log10(to);
        double db = fromDb + (toDb - fromDb) * GLIDE_PART;
        if (Math.abs(toDb - db) < 0.05) return target;
        float next = (float) Math.pow(10.0, db / 20.0);
        return target <= GLIDE_FLOOR && next <= GLIDE_FLOOR * 1.05f ? target : next;
    }

    @Override
    protected double positionGlide() {
        // A sound worked out again as the listener moves glides to where it is now heard from,
        // rather than jumping there. Echo copies follow the listener and are placed every tick.
        return bandMode && !fixedEcho ? GLIDE_PART : 1.0;
    }

    public void setSource(int id) {
        sourceSet = true;
        this.id = id;
        if (blastCopy) wavefront.mc.Blast.started(id, this);
    }

    private static float clamp(float a, float b, float c) {
        return Math.min(Math.max(a,b),c);
    }
}
