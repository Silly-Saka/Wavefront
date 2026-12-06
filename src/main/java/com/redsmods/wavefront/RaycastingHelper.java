package com.redsmods.wavefront;

import com.redsmods.wavefront.ReverbHelpers.EnhancedReverbData;
import com.redsmods.wavefront.ReverbHelpers.ReverbSurfaceData;
import com.redsmods.wavefront.config.Config;
import com.redsmods.wavefront.config.DebugType;
import com.redsmods.wavefront.config.RedsAttenuationType;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import com.redsmods.wavefront.storageclasses.*;
import com.redsmods.wavefront.wrappers.*;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Unique;
import wavefront.mc.AcousticSolver;
import wavefront.mc.SoundClock;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class RaycastingHelper {
    /*
    Raycasting Helper for Red's Sounds (tbh this is what does all the work bc im lazy and don't know how to code lmao
    Colors of rays defined by: https://www.youtube.com/watch?v=u6EuAUjq92k

    White: Normal Bouncing Ray
    Green: Sound Seeking Ray
    Blue: Reverb Seeking Ray
    Red: Sound Seeking Permeated Ray

    Thread Safety go brrrrrrrrrrrrr
     */

    // Queues and other lists that really aren't necessary lmao (i decided to care about readability rather than memory efficiency, sorry users' pcs
    public static final Queue<RedTickableInstance> tickQueue = new LinkedList<>();
    public static final Queue<RedPermeatedSoundInstance> permeatedTickQueue = new LinkedList<>();
    public static final Queue<SoundData> soundQueue = new LinkedList<>();
    public static final ArrayList<SoundInstance> notProcd = new ArrayList<>();
    private static final double SPEED_OF_SOUND_TICKS = 17.15; // 17.15 blocks per gametick
    /** Wavefront: sounds that have been worked out and are waiting to be started, filled from the worker threads. */
    private static final Queue<SoundInstance> soundsReady = new ConcurrentLinkedQueue<>();
    /** Wavefront: the calculations of the current round still running, or null between rounds. */
    private static volatile List<CompletableFuture<Void>> soundTasks;
    /** Wavefront: the moment (System.nanoTime) after which this round stops searching for ways round obstacles. */
    private static volatile long roundDeadline = 0L;
    /** Wavefront: for Show Timings. Set on a worker thread when the sound it is working out ran out of time. */
    private static final ThreadLocal<Boolean> CUT_SHORT = ThreadLocal.withInitial(() -> false);
    private static int ticksSinceWorld;

    // Reverb Stuff
    private static final AtomicReference<Double> distanceFromWallEcho = new AtomicReference<>(0.0);
    private static final AtomicReference<Double> distanceFromWallEchoDenom = new AtomicReference<>(0.0);
    private static final AtomicInteger reverbStrength = new AtomicInteger(0);
    private static final AtomicInteger reverbDenom = new AtomicInteger(0);
    private static final AtomicInteger outdoorLeak = new AtomicInteger(0);
    private static final AtomicInteger outdoorLeakDenom = new AtomicInteger(0);
    private static final AtomicInteger totalRaysHitSurface = new AtomicInteger(0);
    private static final ConcurrentHashMap<String, ReverbSurfaceData> surfaceMaterials = new ConcurrentHashMap<>();
    private static final AtomicInteger totalSurfaceArea = new AtomicInteger(0);
    private static final AtomicReference<Double> averageAbsorption = new AtomicReference<>(0.0);
    private static final AtomicReference<Double> surfaceToVolumeRatio = new AtomicReference<>(0.0);
    private static final AtomicReference<Double> earlyReflectionStrength = new AtomicReference<>(0.0);
    private static final AtomicReference<Double> lateReflectionStrength = new AtomicReference<>(0.0);
    private static final AtomicReference<Double> weightedReverbStrength = new AtomicReference<>(0.0);
    private static final AtomicInteger earlyReflectionCount = new AtomicInteger(0);
    private static final AtomicInteger lateReflectionCount = new AtomicInteger(0);

    // Ray data
    private static final ConcurrentHashMap<SoundData, List<RayHitData>> rayHitsByEntity = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<SoundData, List<RayHitData>> redRaysToTarget = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<SoundData, AveragedSoundData> muffledAveragedResults = new ConcurrentHashMap<>();
    public static final ConcurrentHashMap<SoundInstance, RedTickableInstance> soundInstanceMap = new ConcurrentHashMap<>();
    public static final ConcurrentHashMap<SoundInstance, RedPermeatedSoundInstance> soundPermInstanceMap = new ConcurrentHashMap<>();

    // Thread pool for parallel ray processing
    private static final int THREAD_POOL_SIZE = Math.max(2, Runtime.getRuntime().availableProcessors() - 1);
    // Executors are recreated on demand: shutdown() is called whenever the sound engine is destroyed
    // (reloads, device changes), and a shut-down pool rejects all further tasks.
    private static volatile ExecutorService raycastExecutor = createExecutor(THREAD_POOL_SIZE, "SPP-Raycast");
    private static volatile ExecutorService soundProcessingExecutor = createExecutor(2, "SPP-SoundProcessing");

    private static ExecutorService createExecutor(int threads, String name) {
        java.util.concurrent.atomic.AtomicInteger counter = new java.util.concurrent.atomic.AtomicInteger();
        return Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, name + "-" + counter.incrementAndGet());
            t.setDaemon(true); // never block JVM exit
            return t;
        });
    }

    private static synchronized ExecutorService getRaycastExecutor() {
        if (raycastExecutor.isShutdown())
            raycastExecutor = createExecutor(THREAD_POOL_SIZE, "SPP-Raycast");
        return raycastExecutor;
    }

    /**
     * Wavefront: new sounds have workers of their own, so they never queue behind the sounds
     * already playing that a round is looking at again.
     */
    private static final int NEW_SOUND_THREADS = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 4));
    private static volatile ExecutorService newSoundExecutor = createExecutor(NEW_SOUND_THREADS, "Wavefront-NewSounds");

    private static synchronized ExecutorService getNewSoundExecutor() {
        if (newSoundExecutor.isShutdown())
            newSoundExecutor = createExecutor(NEW_SOUND_THREADS, "Wavefront-NewSounds");
        return newSoundExecutor;
    }

    private static synchronized ExecutorService getSoundProcessingExecutor() {
        if (soundProcessingExecutor.isShutdown())
            soundProcessingExecutor = createExecutor(2, "SPP-SoundProcessing");
        return soundProcessingExecutor;
    }
    private static final AtomicBoolean isRaytracing = new AtomicBoolean(false);
    public static Vec3 playerEyePos = new Vec3(0,0,0);
    private static Vec3[] rayDirections;
    private static int lastRaysCast = -1;
    private static volatile List<CompletableFuture<Void>> rayTasks;

    static {
        surfaceMaterials.put("default", new ReverbSurfaceData(0.05, 0.7, "medium"));
    }

    // SoundSystemMixin Public statics
    public static final Queue<RedPermeatedSoundInstance> FXQueue = new LinkedList<>();
    @Unique
    public static OpenALEffectsHandler fxHandler = new OpenALEffectsHandler();

    // Entrypoint #1
    public static void castBouncingRaysAndDetectSFX(Level world, Player player) {
        try {

            playerEyePos = player.getEyePosition();
            double maxTotalDistance = 16.0 * Config.getInstance().rayLength() * Config.getInstance().bounces(); // Max total distance after all bounces

            Minecraft client = Minecraft.getInstance();
            if (client == null || client.getSoundManager() == null) {
                return;
            }
            workOutNewSounds(client, world, player, playerEyePos);


            // Generate ray directions
            if (Config.getInstance().rays() != lastRaysCast)
                rayDirections = RaycastingHelper.generateRayDirections();
            lastRaysCast = Config.getInstance().rays();

            if (processAndPlayAveragedSounds(world,player,playerEyePos,Arrays.asList(rayDirections), maxTotalDistance,client) == -1)
                return;

            rayHitsByEntity.clear(); // clear list after every call
            redRaysToTarget.clear(); // wow, this was the issue? I feel like a real dumbass now D:
            rayTasks = null;
            isRaytracing.set(false);
            completedRounds++;
            wavefront.mc.Timings.roundEnds();
            settleWaitingSounds();

        } catch (Exception e) {
            // Reset state so one failure doesn't permanently disable raytracing.
            rayTasks = null;
            soundTasks = null;
            isRaytracing.set(false);
            rayHitsByEntity.clear();
            redRaysToTarget.clear();
            System.err.println("Error in player bouncing ray entity detection: " + e);
            e.printStackTrace();
        }
    }

    /**
     * Wavefront: a round has finished, so every sound handed in before it started has been dealt
     * with. Sounds still marked as waiting are forgotten, except those queued for the next round.
     */
    private static void settleWaitingSounds() {
        if (notProcd.isEmpty()) return;
        java.util.Set<SoundInstance> queued = new java.util.HashSet<>(newSoundsInHand);
        for (SoundData waiting : soundQueue) {
            if (waiting.sound instanceof RedSoundInstance red) queued.add(red.getOriginal());
        }
        notProcd.removeIf(sound -> !queued.contains(sound));
    }

    /** Wavefront: new sounds handed to a worker straight away and not yet played (originals). */
    private static final java.util.Set<SoundInstance> newSoundsInHand = ConcurrentHashMap.newKeySet();
    /** Wavefront: the time a worker has for the sound it is on, when it is not part of a round. */
    private static final ThreadLocal<Long> OWN_DEADLINE = new ThreadLocal<>();

    /**
     * Wavefront: new sounds are worked out straight away, each on its own, instead of waiting for
     * the next round. A round also casts the rays for the reverb, which takes far longer than
     * working out a sound, so a new sound waited up to two rounds; and how long a round takes goes
     * up and down as the player moves, turns or the game gets busy. Sounds held back to keep their
     * rhythm then had to be held back by a changing amount, heard as stutter each time it changed
     * (on starting to move, turning, a first lightning strike). Now a new sound waits about one
     * tick, every time. Rounds still look again at the sounds already playing.
     */
    private static void workOutNewSounds(Minecraft client, Level world, Player player, Vec3 eye) {
        Config cfg = Config.getInstance();
        if (!cfg.wavePhysics || !cfg.usesPermeationPath() || soundQueue.isEmpty()) return;
        long allowed = Math.max(1, cfg.searchTimeMs) * 1_000_000L;
        SoundData waiting;
        while ((waiting = soundQueue.poll()) != null) {
            final AveragedSoundData data = calculateWeightedAverages(waiting, new ArrayList<>());
            final SoundInstance original = waiting.sound instanceof RedSoundInstance red ? red.getOriginal() : null;
            if (original != null) newSoundsInHand.add(original);
            try {
                getNewSoundExecutor().execute(() -> {
                    long began = System.nanoTime();
                    CUT_SHORT.set(false);
                    OWN_DEADLINE.set(began + allowed);
                    try {
                        playMuffled(client, data, eye, 1f, 1f, world, player);
                    } catch (Throwable t) {
                        if (original != null) newSoundsInHand.remove(original);
                    } finally {
                        OWN_DEADLINE.remove();
                        wavefront.mc.Timings.sound(System.nanoTime() - began, CUT_SHORT.get());
                        askToPlay();
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException e) {
                if (original != null) newSoundsInHand.remove(original);
            }
        }
    }

    public static void playQueuedObjects() {
        ticksSinceWorld++;
        decideWaitingBlasts();
        playReadySounds();
    }

    private static final java.util.concurrent.atomic.AtomicBoolean playAsked = new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * Wavefront: called by a worker that has just got a new sound ready. The game thread starts
     * it at its next frame, rather than at the next tick up to 50 ms later.
     */
    private static void askToPlay() {
        if (!playAsked.compareAndSet(false, true)) return;
        try {
            Minecraft.getInstance().execute(() -> {
                playAsked.set(false);
                try {
                    playReadySounds();
                } catch (Throwable ignored) {
                    // the next tick tries again
                }
            });
        } catch (Throwable t) {
            playAsked.set(false);
        }
    }

    /**
     * Starts every sound that has been worked out. Game thread only.
     *
     * (Ready sounds used to wait until a whole round of background work was over. Each sound is
     * timed from when the game made it now, so that is no longer needed, and it made every new
     * sound wait for the slowest sound already playing being looked at again: with rain and mobs,
     * or rain and moving, all sound came late, as if the game were lagging.)
     */
    private static void playReadySounds() {
        if (soundsReady.isEmpty())
            return;

        Minecraft client = Minecraft.getInstance();

        List<SoundInstance> soundsToPlay = new ArrayList<>();
        for (SoundInstance ready = soundsReady.poll(); ready != null; ready = soundsReady.poll()) {
            soundsToPlay.add(ready);
        }

        // Wavefront: each sound is timed on the audio device's clock from when the game made it,
        // held back by the same amount as every other sound and then by its own travel time. The
        // gaps between sounds stay as the game made them, exact to one audio sample, however the
        // background work bunched them up (see SoundRhythm). A sound whose moment has already
        // gone by starts as soon as it can.
        Config cfg = Config.getInstance();
        boolean timed = cfg.wavePhysics && SoundClock.supported();
        long now = timed ? SoundClock.now() : 0L;
        if (now == 0L) timed = false;
        long soonest = now + SoundClock.LEAD_NANOS;
        long hold = 0L;
        if (timed) {
            for (SoundInstance newSound : soundsToPlay) {
                if (newSound instanceof RedPermeatedSoundInstance s && !s.isFixedEcho()) wavefront.mc.SoundRhythm.waited(s.getMadeAtNanos(), now);
            }
            hold = wavefront.mc.SoundRhythm.hold(now);
        }

        for (SoundInstance newSound : soundsToPlay) {
            if (timed && newSound instanceof RedPermeatedSoundInstance s) {
                double travel = cfg.soundDelay ? s.getDelaySeconds() : 0.0;
                long made = s.getMadeAtNanos();
                long start = made != 0L
                        ? Math.max(soonest, SoundClock.startTime(made + hold, travel))
                        : SoundClock.startTime(soonest, travel); // not known when it was made: timed from now, as before
                if (cfg.soundDelay || made != 0L) s.setStartNanos(start);
            }
            if (newSound instanceof RedTickableInstance stand) {
                notProcd.remove(stand.original());
                newSoundsInHand.remove(stand.original());
            }
            client.getSoundManager().play(newSound);
        }
    }

    public static int processAndPlayAveragedSounds(Level world, Player player, Vec3 playerEyePos,
                                                   List<Vec3> rayDirections,
                                                   double maxTotalDistance, Minecraft client) {

        // Wavefront: the per-sound calculations run on worker threads and the game never waits for
        // them. While a round is still going, come back next tick.
        List<CompletableFuture<Void>> running = soundTasks;
        if (running != null) {
            if (!CompletableFuture.allOf(running.toArray(new CompletableFuture[0])).isDone()) return -1;
            soundTasks = null;
            return 0;
        }

        if (processRaysWithAveraging(world, player, playerEyePos, rayDirections, maxTotalDistance) == -1) // return if still processing.
            return -1;

        // Calculate averages for each entity (this part is fast, so keep sequential)
        Map<SoundData, AveragedSoundData> averagedResults = new ConcurrentHashMap<>();
        muffledAveragedResults.clear();

        // Process normal ray hits
        for (Map.Entry<SoundData, List<RayHitData>> entry : rayHitsByEntity.entrySet()) {
            SoundData entity = entry.getKey();
            List<RayHitData> rayHits = entry.getValue();
            AveragedSoundData averagedData = calculateWeightedAverages(entity, rayHits);
            averagedResults.put(entity, averagedData);
        }

        // Process permeated ray hits
        for (Map.Entry<SoundData, List<RayHitData>> entry : redRaysToTarget.entrySet()) {
            SoundData entity = entry.getKey();
            List<RayHitData> rayHits = entry.getValue();
            AveragedSoundData averagedData = calculateWeightedAverages(entity, rayHits);
            muffledAveragedResults.put(entity, averagedData);
        }

        if (averagedResults.isEmpty() && muffledAveragedResults.isEmpty()) {
            return 0;
        }

        roundDeadline = System.nanoTime() + Math.max(1, Config.getInstance().searchTimeMs) * 1_000_000L;
        List<CompletableFuture<Void>> soundTasks = new ArrayList<>();
        if(!Config.getInstance().usesPermeationPath()) { // force no regular processing if permeation is enabled
            for (AveragedSoundData avgData : averagedResults.values()) {
                CompletableFuture<Void> task = CompletableFuture.runAsync(() ->
                                playAveragedSoundWithAdjustments(client, avgData, playerEyePos, 1.0f, 1.0f),
                        getSoundProcessingExecutor());
                soundTasks.add(task);
            }
        }

        if(Config.getInstance().usesPermeationPath()) {
            for (AveragedSoundData avgData : muffledAveragedResults.values()) {
                CompletableFuture<Void> task = CompletableFuture.runAsync(() -> {
                            long began = System.nanoTime();
                            CUT_SHORT.set(false);
                            try {
                                playMuffled(client, avgData, playerEyePos, 1f, 1f, world, player);
                            } finally {
                                wavefront.mc.Timings.sound(System.nanoTime() - began, CUT_SHORT.get());
                            }
                        },
                        getSoundProcessingExecutor());
                soundTasks.add(task);
            }
        }

        // Wavefront: do not wait here. Waiting froze the game for as long as the calculations took.
        if (CompletableFuture.allOf(soundTasks.toArray(new CompletableFuture[0])).isDone()) return 0;
        RaycastingHelper.soundTasks = soundTasks;
        return -1;
    }

    // Advanced method with volume and pitch adjustment based on confidence
    public static void playAveragedSoundWithAdjustments(Minecraft client, AveragedSoundData avgData, Vec3 playerPos,
                                                        float volumeMultiplier, float pitchMultiplier) {
        if (client == null || client.level == null || avgData == null) {
            return;
        }

        try {
            // Calculate the target position
            Vec3 targetPosition = playerPos.add(avgData.averageDirection.scale(avgData.averageDistance));
            if (avgData.totalWeight == 0)
                targetPosition = avgData.soundEntity.position; // make sound appear at its original source

            // Get original sound properties
            SoundInstance originalSound = avgData.soundEntity.sound;
            if(avgData.totalWeight == 0 && originalSound instanceof RedTickableInstance) {
                ((RedTickableInstance) originalSound).setTargetVolume(0);
                ((RedTickableInstance) originalSound).setTargetPosition(((RedTickableInstance) originalSound).getOriginalPosition());
                ((RedTickableInstance) originalSound).setAttenuationMultiplier(0);
                return;
            }
            // Calculate adjusted volume based on ray count and weight (confidence-based)
            float baseVolume;

            if (originalSound instanceof RedTickableInstance)
                baseVolume = ((RedTickableInstance) originalSound).getOriginalVolume();
            else
                baseVolume = ((RedSoundInstance) originalSound).original.getVolume();

            float confidenceMultiplier;
            float attenuationMultiplier = 1;
            if (Config.getInstance().attenuationType == RedsAttenuationType.VERCIDIUM_INVERSE_SQUARE) {
                confidenceMultiplier = (float) avgData.rayCount / Math.max(totalRaysHitSurface.get(), 1);
                attenuationMultiplier = 1.0f / (float) Math.pow(Math.max(avgData.averageDistance,0.01),2);
            } else if (Config.getInstance().attenuationType == RedsAttenuationType.VERCIDIUM_LINEAR) {
                confidenceMultiplier = (float) avgData.rayCount / Math.max(totalRaysHitSurface.get(), 1);
                attenuationMultiplier = 1.0f / (float) Math.max(avgData.averageDistance,0.01);
            }
            else // maintain old behavior if someone still wants it
                confidenceMultiplier = (float) avgData.totalWeight / Config.getInstance().rays() * Config.getInstance().bounces();
            float adjustedVolume = baseVolume * volumeMultiplier * confidenceMultiplier * attenuationMultiplier;

            // Calculate adjusted pitch
            float basePitch = originalSound.getPitch();
            float adjustedPitch = basePitch * pitchMultiplier;
            RedTickableInstance newSound;

            // Create positioned sound with adjustments
            if (originalSound instanceof RedTickableInstance) { // update pos of sounds
                ((RedTickableInstance) originalSound).setTargetPosition(targetPosition);
                ((RedTickableInstance) originalSound).setTargetVolume(Math.max(0.01f, Math.min(1.0f, adjustedVolume)));
                ((RedTickableInstance) originalSound).setAttenuationMultiplier(attenuationMultiplier);
                return;
            } else if (((RedSoundInstance) originalSound) instanceof TickableSoundInstance) {
                newSound = new RedTickableInstance(originalSound.getSound(),originalSound.getSource(),targetPosition,Math.max(0.001f, Math.min(1.0f, adjustedVolume)),Math.max(0.5f, Math.min(2.0f, adjustedPitch)),((RedSoundInstance) originalSound).getOriginal(), attenuationMultiplier);
            } else {
                newSound = new RedTickableInstance(originalSound.getSound(),originalSound.getSource(),targetPosition,Math.max(0.001f, Math.min(1.0f, adjustedVolume)),Math.max(0.5f, Math.min(2.0f, adjustedPitch)),((RedSoundInstance) originalSound).getOriginal(), attenuationMultiplier);
            }

            soundInstanceMap.put(((RedSoundInstance) originalSound).getOriginal(),newSound);
            if (Config.getInstance().debug == DebugType.ACTION_BAR) wavefront.mc.Platform.tell(Component.literal(((RedSoundInstance) originalSound).getOriginal().toString()), true);
            if (Config.getInstance().debug == DebugType.CHAT) wavefront.mc.Platform.tell(Component.literal(((RedSoundInstance) originalSound).getOriginal().toString()), false);

            queueSound(newSound);

        } catch (Exception e) {
            System.err.println("Error playing adjusted averaged sound: " + e.getMessage());
        }
    }

    public static void playMuffled(Minecraft client, AveragedSoundData avgData, Vec3 playerPos,
                                   float volumeMultiplier, float pitchMultiplier, Level world, Player player) {
        if (client == null || client.level == null || avgData == null) {
            return;
        }

        try {
            // Calculate the target position
            Vec3 targetPosition = playerPos.add(avgData.averageDirection.scale(avgData.averageDistance));
            if (avgData.totalWeight == 0)
                targetPosition = avgData.soundEntity.position; // make sound stay where it was last tick.

            // Get original sound properties
            SoundInstance originalSound = avgData.soundEntity.sound;

            // Calculate adjusted volume based on ray count and weight (confidence-based)
            float baseVolume;
            if (originalSound instanceof RedTickableInstance)
                baseVolume = ((RedTickableInstance) originalSound).getOriginalVolume();
            else
                baseVolume = ((RedSoundInstance) originalSound).original.getVolume();

            if (Config.getInstance().wavePhysics) {
                playWithPhysics(client, avgData, playerPos, baseVolume * volumeMultiplier,
                        originalSound.getPitch() * pitchMultiplier, world, player);
                return;
            }

            float confidenceMultiplier;
            float attenuationMultiplier = 1;
            if (Config.getInstance().attenuationType == RedsAttenuationType.VERCIDIUM_INVERSE_SQUARE) {
                confidenceMultiplier = (float) avgData.rayCount / Math.max(totalRaysHitSurface.get(), 1);
                attenuationMultiplier = 1.0f / (float) Math.pow(Math.max(avgData.averageDistance,0.01),2);
            } else if (Config.getInstance().attenuationType == RedsAttenuationType.VERCIDIUM_LINEAR) {
                confidenceMultiplier = (float) avgData.rayCount / Math.max(totalRaysHitSurface.get(), 1);
                attenuationMultiplier = 1.0f / (float) Math.max(avgData.averageDistance,0.01);
            }
            else // maintain old behavior if someone still wants it
                confidenceMultiplier = (float) avgData.totalWeight / Config.getInstance().rays() * Config.getInstance().bounces();
            float permeationIndex = (float) avgData.averageMuffle;

            // Shortcut Directionality Logic
            if(Config.getInstance().shortcutDirectionality && hasLineOfSight(world, player, originalSound) && originalSound instanceof RedTickableInstance) {
                targetPosition = ((RedTickableInstance) originalSound).getOriginalPosition();
                // Force confidence to 1 if LOS is there
                confidenceMultiplier = 1; // bc 100% confident or whatever
            } else if (Config.getInstance().shortcutDirectionality && hasLineOfSight(world, player, originalSound)){
                targetPosition = new Vec3(originalSound.getX(),originalSound.getY(),originalSound.getZ());
                confidenceMultiplier = 1;
            }

            float adjustedVolume = baseVolume * volumeMultiplier * confidenceMultiplier * attenuationMultiplier * permeationIndex;

            // Calculate adjusted pitch
            float basePitch = originalSound.getPitch();
            float adjustedPitch = basePitch * pitchMultiplier;

            // make it so it mutes sounds when no rays make it
            if(avgData.totalWeight == 0 && originalSound instanceof RedPermeatedSoundInstance) {
                ((RedPermeatedSoundInstance) originalSound).setTargetVolume(0);
                ((RedPermeatedSoundInstance) originalSound).setTargetPosition(((RedTickableInstance) originalSound).getOriginalPosition());
                ((RedPermeatedSoundInstance) originalSound).setPermeationIndex(0);
                ((RedTickableInstance) originalSound).setAttenuationMultiplier(0);
                return;
            }

            if (originalSound instanceof RedTickableInstance) { // update pos of sounds
                ((RedPermeatedSoundInstance) originalSound).setTargetPosition(targetPosition);
                ((RedPermeatedSoundInstance) originalSound).setTargetVolume(adjustedVolume);
                ((RedPermeatedSoundInstance) originalSound).setPermeationIndex(permeationIndex);
                ((RedTickableInstance) originalSound).setAttenuationMultiplier(attenuationMultiplier);
                return;
            }

            RedPermeatedSoundInstance newSound;
            // Create positioned sound with adjustments
            newSound = new RedPermeatedSoundInstance(originalSound.getSound(),originalSound.getSource(),targetPosition,Math.max(0.01f, adjustedVolume),adjustedPitch,((RedSoundInstance) originalSound).getOriginal(), permeationIndex, attenuationMultiplier);
            soundPermInstanceMap.put(((RedSoundInstance) originalSound).getOriginal(), newSound);

            if (Config.getInstance().debug == DebugType.ACTION_BAR) wavefront.mc.Platform.tell(Component.literal(((RedSoundInstance) originalSound).getOriginal().toString()), true);
            else if (Config.getInstance().debug == DebugType.CHAT) wavefront.mc.Platform.tell(Component.literal(((RedSoundInstance) originalSound).getOriginal().toString()), false);

            queueSound(newSound);

        } catch (Exception e) {
            System.err.println("Error playing adjusted averaged sound: " + e.getMessage());
        }
    }

    /**
     * Wavefront mode. Solves the sound once with the block database: loss through the blocks on
     * the straight line, plus every route that bends round an edge or through an opening. The
     * sound is then placed where it appears to come from, and its filter is set from the result.
     */
    private static void playWithPhysics(Minecraft client, AveragedSoundData avgData, Vec3 playerPos,
                                        float volume, float pitch, Level world, Player player) {
        SoundInstance originalSound = avgData.soundEntity.sound;
        Vec3 madeAt = originalSound instanceof RedTickableInstance
                ? ((RedTickableInstance) originalSound).getOriginalPosition()
                : avgData.soundEntity.position;
        // Wavefront: weather is not made where the game puts it. Rain is heard from the top of the
        // block it lands on, not from inside it, and thunder from up the bolt, not from the ground.
        Vec3 sourcePos = originalSound.getSource() == net.minecraft.sounds.SoundSource.WEATHER
                ? AcousticSolver.weatherLeavesFrom(world, player, playerPos, madeAt, wavefront.acoustics.Earshot.heardEverywhere(volume))
                : madeAt;

        Long own = OWN_DEADLINE.get();
        long deadline = own != null ? own : roundDeadline;
        double coupling = wavefront.acoustics.StructureBorne.coupling(wavefront.mc.Platform.soundName(originalSound));
        AcousticSolver.Solved solved = AcousticSolver.solveShared(world, player, playerPos, sourcePos, deadline, coupling);
        if (solved.partial) CUT_SHORT.set(true);
        // Out of time before the ways round were found. A sound already playing keeps what it has,
        // and is looked at again next round, so it never dips for a moment.
        if (solved.partial && originalSound instanceof RedPermeatedSoundInstance) return;
        boolean lateInRound = System.nanoTime() > deadline;
        float echoVolume = volume; // echoes work out their own fall-off from the sound's full volume

        // With the engine's own distance fall-off switched off, apply the vanilla fall-off here
        // using the length of the path the sound really travelled.
        if (!Config.getInstance().experimentalReverb) {
            float range = 16f * Math.max(volume, 1f);
            volume *= Math.max(0f, 1f - solved.pathLength / range);
        }

        // Lightning's recordings (the thunder and the crack of the strike) already hold their own
        // rumble and rolling echoes. Given the mod's extra bass and echo copies on top, close
        // lightning came out about 10 dB louder than vanilla and set off the game's loudness
        // limiter, which turned every other sound down and back up with each rumble: heard as sound
        // cutting in and out. Lightning gets neither (it keeps the reverb). Rain is played far
        // quieter than 1, lightning at 1 or more.
        boolean thunder = originalSound.getSource() == net.minecraft.sounds.SoundSource.WEATHER
                && (originalSound instanceof RedPermeatedSoundInstance p ? p.getVolume() : volume) >= 1f;
        float bassSend = thunder ? 0f : solved.bassSend; // (solved may be shared with other sounds: not changed)
        // A voice is quieter and duller from behind whoever made it.
        SoundInstance speaker = originalSound instanceof RedPermeatedSoundInstance faced ? faced.originalSound()
                : originalSound instanceof RedSoundInstance plain ? plain.getOriginal() : null;
        double[] facing = wavefront.mc.SourceFacing.factors(speaker, sourcePos, playerPos);
        float bandGain = solved.gain, bandLF = solved.gainLF, bandHF = solved.gainHF;
        if (facing != null) {
            bandGain *= (float) facing[0];
            bandLF = Math.min(1f, bandLF * (float) facing[1]);
            bandHF = Math.min(1f, bandHF * (float) facing[2]);
        }

        if (originalSound instanceof RedPermeatedSoundInstance) { // a sound that is already playing
            RedPermeatedSoundInstance playing = (RedPermeatedSoundInstance) originalSound;
            playing.setTargetPosition(solved.position);
            playing.setTargetVolume(volume);
            playing.setBandGains(bandGain, bandLF, bandHF, false);
            playing.setBassSend(bassSend, false);
            playing.setSubtitleLook(wavefront.mc.Subtitles.heard(echoVolume, solved), wavefront.mc.Subtitles.muffled(solved));
            playing.setAttenuationMultiplier(1f);
            if (wavefront.mc.SoundDots.on()) wavefront.mc.SoundDots.emit(world, player, playerPos, sourcePos, originalSound.getSource().name(), echoVolume, solved, true);
            if (!lateInRound && !thunder) updateEchoes(world, player, playerPos, sourcePos, playing, echoVolume, solved.seconds);
            return;
        }
        if (originalSound instanceof RedTickableInstance) return; // classic-mode sound left over from a settings change

        SoundInstance original = ((RedSoundInstance) originalSound).getOriginal();
        // A one-off sound of which practically nothing reaches the listener is not played at all.
        // The usual case is a trial chamber or a mob farm under the ground nearby: dozens of hums
        // and groans, each muffled to nothing by the earth but each still a sound the audio
        // library has to mix (with Directional Audio, for each ear). On a player's computer the
        // spawners of a buried trial chamber were 61 of the 82 sounds playing.
        if (!solved.partial && !(original instanceof TickableSoundInstance) && !original.isLooping()
                && wavefront.mc.Subtitles.heard(echoVolume, solved) * (facing != null ? (float) facing[0] : 1f) < SILENT) {
            wavefront.mc.Voices.silent.incrementAndGet();
            return;
        }
        // With Directional Audio on, rain is played from a ready-made left-right copy that skips
        // the per-ear shaping (see FlatRain). Such a copy gets no fall-off with distance from the
        // audio library, so it is given it here, as the game's own would have.
        int flatPlace = -1;
        boolean rain = originalSound.getSource() == net.minecraft.sounds.SoundSource.WEATHER && !wavefront.acoustics.Earshot.heardEverywhere(volume);
        if (rain && originalSound.getSound() != null) {
            flatPlace = wavefront.mc.FlatRain.placeFor(originalSound.getSound(),
                    solved.position.x - playerPos.x, solved.position.z - playerPos.z, player.getYRot());
            if (flatPlace >= 0 && Config.getInstance().experimentalReverb) {
                float reach = Math.max(volume, 1f) * originalSound.getSound().getAttenuationDistance();
                volume *= Math.max(0f, 1f - (float) solved.position.distanceTo(playerPos) / Math.max(1f, reach));
            }
        }
        RedPermeatedSoundInstance newSound = new RedPermeatedSoundInstance(
                originalSound.getSound(), originalSound.getSource(), solved.position,
                Math.max(0.01f, volume), pitch, original, 1f, 1f);
        newSound.setFlatPlace(flatPlace);
        newSound.setBandGains(bandGain, bandLF, bandHF, true);
        newSound.setBassSend(bassSend, true);
        newSound.setSubtitleLook(wavefront.mc.Subtitles.heard(echoVolume, solved), wavefront.mc.Subtitles.muffled(solved));
        newSound.setMakerVelocity(wavefront.mc.Doppler.makerVelocity(original));
        if (wavefront.mc.SoundDots.on()) wavefront.mc.SoundDots.emit(world, player, playerPos, sourcePos, originalSound.getSource().name(), echoVolume, solved, false);
        newSound.setDelaySeconds(solved.seconds); // 343 blocks per second in air, faster under water
        // Rain keeps what it was worked out to be when it started (see RedPermeatedSoundInstance).
        if (originalSound.getSource() == net.minecraft.sounds.SoundSource.WEATHER) {
            if (wavefront.acoustics.Earshot.heardEverywhere(volume)) {
                newSound.setSpread(wavefront.mc.SourceSize.THUNDER);
            } else {
                newSound.setKeepFirstResult(true);
                newSound.setSpread(wavefront.mc.SourceSize.RAIN);
            }
        }
        newSound.setMadeAtNanos(wavefront.mc.SoundRhythm.madeAt(original));
        soundPermInstanceMap.put(original, newSound);

        if (Config.getInstance().debug == DebugType.ACTION_BAR) wavefront.mc.Platform.tell(Component.literal(
                physicsDebugLine(original, solved)), true);
        else if (Config.getInstance().debug == DebugType.CHAT) wavefront.mc.Platform.tell(Component.literal(
                physicsDebugLine(original, solved)), false);

        queueSound(newSound);
        if (!lateInRound && !thunder) queueEchoes(world, player, playerPos, sourcePos, originalSound, original, newSound, echoVolume, pitch);
        // (The blast wave goes by where the bang was made: thunder's rumble in a cave comes from where the bolt hit.)
        queueBlast(world, playerPos, madeAt, originalSound, original, echoVolume, volume, pitch, solved);
    }

    /**
     * Wavefront: the blast wave. For a loud bang, asks the bass simulation how much of its rumble
     * keeps arriving after the bang itself, and adds that as a few bass-only copies of the sound,
     * each a little later than the last. In the open there is nothing to add. Between walls the
     * bang is heard rolling in.
     *
     * @param fullVolume the volume the sound was made at
     * @param volume     the volume it plays at, after the fall-off with distance
     */
    private static void queueBlast(Level world, Vec3 playerPos, Vec3 sourcePos, SoundInstance originalSound, SoundInstance original,
                                   float fullVolume, float volume, float pitch, AcousticSolver.Solved solved) {
        queueBlast(world, playerPos, sourcePos, originalSound, original, fullVolume, volume, pitch, solved, System.nanoTime(), false);
    }

    /** A bang whose recording is still being listened to. It is decided a moment later. */
    private record WaitingBlast(Level world, Vec3 playerPos, Vec3 sourcePos, SoundInstance originalSound, SoundInstance original,
                                float fullVolume, float volume, float pitch, AcousticSolver.Solved solved, long madeAt) {}

    private static final Queue<WaitingBlast> waitingBlasts = new ConcurrentLinkedQueue<>();
    /** How long a bang waits for its recording to be measured before the older rule of name and loudness decides. */
    private static final long BLAST_WAIT_NANOS = 200_000_000L;

    /** Called every tick: decides the bangs that were waiting for their recording to be measured. */
    private static void decideWaitingBlasts() {
        for (int n = waitingBlasts.size(); n > 0; n--) {
            WaitingBlast w = waitingBlasts.poll();
            if (w == null) break;
            boolean lastTry = System.nanoTime() - w.madeAt > BLAST_WAIT_NANOS;
            queueBlast(w.world, w.playerPos, w.sourcePos, w.originalSound, w.original, w.fullVolume, w.volume, w.pitch, w.solved, w.madeAt, lastTry);
        }
    }

    /**
     * @param madeAt  when the bang itself was handed over to be played (System.nanoTime)
     * @param lastTry true if the recording's measurement has been waited for long enough
     */
    private static void queueBlast(Level world, Vec3 playerPos, Vec3 sourcePos, SoundInstance originalSound, SoundInstance original,
                                   float fullVolume, float volume, float pitch, AcousticSolver.Solved solved, long madeAt, boolean lastTry) {
        try {
            Config cfg = Config.getInstance();
            if (!cfg.blastWave || !cfg.waveBass || cfg.blastStrength <= 0f || !cfg.soundDelay || !SoundClock.supported()) return;
            boolean brief = !(original instanceof TickableSoundInstance) && !original.isLooping() && !originalSound.getSound().shouldStream();
            if (!brief) return;
            // Music is never a bang: a note block's bass is sudden and deep, but it is an instrument.
            net.minecraft.sounds.SoundSource kind = original.getSource();
            if (kind == net.minecraft.sounds.SoundSource.RECORDS || kind == net.minecraft.sounds.SoundSource.MUSIC) return;
            // How much of a bang it is: told by listening to the recording where that could be done, by name otherwise.
            wavefront.acoustics.SoundShape.Measure measure = wavefront.mc.SoundMeasures.of(originalSound.getSound());
            if (measure == null && !lastTry && wavefront.mc.SoundMeasures.pending(originalSound.getSound())) {
                // The first time this sound has ever been played, and its recording is still being
                // listened to. The rumble begins a tenth of a second after the bang and goes
                // on for half a second, so there is time to wait for the answer: at worst the
                // first part of the rumble is missed.
                waitingBlasts.add(new WaitingBlast(world, playerPos, sourcePos, originalSound, original, fullVolume, volume, pitch, solved, madeAt));
                return;
            }
            double bang = wavefront.acoustics.BlastWave.bang(wavefront.mc.Platform.soundName(original), fullVolume, true, measure);
            if (bang <= 0.0) return;
            // If the answer was waited for, the bang is already on its way: the copies start that much sooner.
            // (Not needed when the bang's own time is known: then every copy is timed from it anyway.)
            double waited = Math.max(0.0, (System.nanoTime() - madeAt) / 1e9);
            if (waited < 0.02 || wavefront.mc.SoundRhythm.madeAt(original) != 0L) waited = 0.0;
            wavefront.acoustics.BassField field = wavefront.mc.BassLayer.fieldFor(world, playerPos);
            if (field == null) return;
            // The bang's own bass at the listener: what gets through the main filter, plus what the bass channel adds.
            double bass = Math.min(1.0, solved.gain * solved.gainLF + solved.bassSend);
            float[] copies = wavefront.acoustics.BlastWave.copies(field.late(sourcePos.x, sourcePos.y, sourcePos.z), bass, cfg.blastStrength * bang);
            int wanted = 0;
            for (int k = 0; k < copies.length; k++) {
                // A copy whose moment has already gone by is left out.
                if (solved.seconds + wavefront.acoustics.WaveGrid.LATE_MIDDLES[k] - waited < 0.0) copies[k] = 0f;
                if (copies[k] > 0f) wanted++;
            }
            if (wanted == 0 || !wavefront.mc.Voices.roomForAll(wanted) || !wavefront.mc.Blast.claim(wanted)) return;
            for (int k = 0; k < copies.length; k++) {
                if (copies[k] <= 0f) continue;
                RedPermeatedSoundInstance copy = new RedPermeatedSoundInstance(
                        originalSound.getSound(), originalSound.getSource(), solved.position,
                        Math.max(0.01f, volume), pitch, original, 1f, 1f);
                copy.setFixedEcho(true);
                copy.setBlastCopy(true);
                copy.setMadeAtNanos(wavefront.mc.SoundRhythm.madeAt(original));
                copy.setBandGains(0f, 1f, 1f, true); // nothing of it is heard directly: it is there for its bass alone
                copy.setBassSend(copies[k], true);
                copy.setSubtitleLook(0f, false); // and it gets no subtitle
                copy.setDelaySeconds((float) (solved.seconds + wavefront.acoustics.WaveGrid.LATE_MIDDLES[k] - waited));
                queueSound(copy);
            }
        } catch (Exception e) {
            System.err.println("Error adding the blast wave: " + e.getMessage());
        }
    }

    /** Wavefront: the line shown by the debug setting for each new sound. */
    private static String physicsDebugLine(SoundInstance original, AcousticSolver.Solved solved) {
        return String.format("%s  gain %.2f  bass %.2f +%.2f%s  treble %.2f  path %.1f  delay %.0f ms%s", wavefront.mc.Platform.soundName(original),
                solved.gain, solved.gainLF, solved.bassSend, (solved.waveBass ? String.format(" (wave, %.0f ms)", wavefront.mc.BassLayer.lastMillis) : "") + (solved.throughBlocks ? " (through blocks)" : ""),
                solved.gainHF, solved.pathLength, solved.seconds * 1000f, SoundClock.exact() ? "" : " (timed by timer)");
    }

    /**
     * Wavefront: adds the distinct echoes of a sound that has just started. Each echo is a second
     * copy of the sound, placed in the direction of the surface it bounced off, started late by
     * the length of its longer path and made quieter by its filter.
     *
     * Music and looping sounds get echoes too when that setting is on. Their copies last as long
     * as the sound does and are re-aimed as the listener moves. Loops also gain echoes later, as
     * surfaces come into play (see updateEchoes); streamed music only gets the ones found here.
     */
    private static void queueEchoes(Level world, Player player, Vec3 playerPos, Vec3 sourcePos, SoundInstance originalSound,
                                    SoundInstance original, RedPermeatedSoundInstance main, float volume, float pitch) {
        try {
            Config cfg = Config.getInstance();
            if (!cfg.echoes || !cfg.soundDelay || !SoundClock.supported()) return;
            boolean continuous = original instanceof TickableSoundInstance || original.isLooping() || originalSound.getSound().shouldStream();
            if (continuous && !cfg.echoContinuous) return;
            // Rain is many sounds from all round, so its echoes come from everywhere at once: they
            // are the reverb it already gets, not echoes anyone could pick out. Copies of it only
            // added to the number of sounds playing at once, which Directional Audio pays for.
            if (originalSound.getSource() == net.minecraft.sounds.SoundSource.WEATHER && wavefront.mc.Voices.enabled) return;

            for (AcousticSolver.EchoResult echo : loudestThatFit(AcousticSolver.echoes(world, player, playerPos, sourcePos, echoLoudness(playerPos, sourcePos, volume)))) {
                RedPermeatedSoundInstance copy = new RedPermeatedSoundInstance(
                        originalSound.getSound(), originalSound.getSource(), echo.position,
                        Math.max(0.01f, volume), pitch, original, 1f, 1f);
                copy.setFixedEcho(true);
                copy.setMadeAtNanos(main.getMadeAtNanos());
                copy.setEchoDirection(echo.direction);
                copy.setEchoBounce(echo.bounce);
                copy.setBandGains(echoFilterGain(echo.gain, volume), echo.gainLF, echo.gainHF, true);
                copy.setSubtitleLook(Math.min(1f, volume) * echo.gain, false); // how loud the echo is to the listener
                copy.setDelaySeconds(echo.seconds);
                // A loop's echo can be started again later, so it need not hold a channel while silent.
                copy.setRetireWhenSilent(original.isLooping() && !originalSound.getSound().shouldStream());
                main.getEchoCopies().add(copy);
                queueSound(copy);
            }
        } catch (Exception e) {
            System.err.println("Error adding echoes: " + e.getMessage());
        }
    }

    /**
     * Wavefront: keeps the echoes of a playing sound up to date. Each echo is re-aimed; one whose
     * surface is no longer there fades to silence; and a looping sound gains a new echo whenever
     * a surface comes into play, which is what lets a moving minecart echo off walls it reaches.
     *
     * @param directSeconds how long the sound itself currently takes to reach the listener
     */
    private static void updateEchoes(Level world, Player player, Vec3 playerPos, Vec3 sourcePos,
                                     RedPermeatedSoundInstance main, float volume, float directSeconds) {
        try {
            Config cfg = Config.getInstance();
            // A new echo has to start partway through the sound, in step with it. That works for
            // loops held in memory, not for streamed music.
            boolean canJoin = cfg.echoes && cfg.echoContinuous && cfg.soundDelay && SoundClock.supported()
                    && main.isLooping() && !main.getSound().shouldStream();
            main.getEchoCopies().removeIf(RedPermeatedSoundInstance::isStopped);
            if (main.getEchoCopies().isEmpty() && !canJoin) return;

            List<AcousticSolver.EchoResult> now = AcousticSolver.echoes(world, player, playerPos, sourcePos, echoLoudness(playerPos, sourcePos, volume));
            boolean[] covered = new boolean[Direction.values().length];
            Vec3 moving = main.getSourceVelocity();
            for (RedPermeatedSoundInstance copy : main.getEchoCopies()) {
                covered[copy.getEchoDirection()] = true;
                // The mirror image moves like the source, with the part towards the surface reversed.
                Direction.Axis axis = Direction.values()[copy.getEchoDirection()].getAxis();
                copy.setEchoVelocity(new Vec3(axis == Direction.Axis.X ? -moving.x : moving.x,
                        axis == Direction.Axis.Y ? -moving.y : moving.y, axis == Direction.Axis.Z ? -moving.z : moving.z));
                AcousticSolver.EchoResult match = null;
                for (AcousticSolver.EchoResult echo : now) {
                    if (echo.direction == copy.getEchoDirection()) match = echo;
                }
                copy.setTargetVolume(Math.max(0.01f, volume));
                if (match == null) {
                    copy.setBandGains(0f, 1f, 1f, false);
                } else {
                    copy.setEchoBounce(match.bounce);
                    copy.setBandGains(echoFilterGain(match.gain, volume), match.gainLF, match.gainHF, false);
                }
            }

            if (!canJoin || main.alSource() <= 0) return;
            List<AcousticSolver.EchoResult> joining = new java.util.ArrayList<>();
            for (AcousticSolver.EchoResult echo : now) if (!covered[echo.direction]) joining.add(echo);
            for (AcousticSolver.EchoResult echo : loudestThatFit(joining)) {
                RedPermeatedSoundInstance copy = main.newEchoCopy(echo.position, Math.max(0.01f, volume));
                copy.setEchoDirection(echo.direction);
                copy.setEchoBounce(echo.bounce);
                copy.setBandGains(0f, echo.gainLF, echo.gainHF, true); // fade in from silence
                copy.setBandGains(echoFilterGain(echo.gain, volume), echo.gainLF, echo.gainHF, false);
                copy.setDelaySeconds(echo.seconds);
                copy.setFollowSource(main.alSource());
                copy.setFollowLag(Math.max(0f, echo.seconds - directSeconds));
                copy.setRetireWhenSilent(true);
                main.getEchoCopies().add(copy);
                queueSound(copy);
            }
        } catch (Exception e) {
            System.err.println("Error updating echoes: " + e.getMessage());
        }
    }

    /**
     * Wavefront: of the echoes found, as many as there is room to play (see wavefront.mc.Voices),
     * loudest first.
     */
    private static List<AcousticSolver.EchoResult> loudestThatFit(List<AcousticSolver.EchoResult> echoes) {
        int room = wavefront.mc.Voices.room(echoes.size());
        if (room >= echoes.size()) return echoes;
        if (room == 0) return List.of();
        List<AcousticSolver.EchoResult> loudest = new java.util.ArrayList<>(echoes);
        loudest.sort((a, b) -> Float.compare(b.gain, a.gain));
        return loudest.subList(0, room);
    }

    /** How loud the sound itself is at the listener under Minecraft's distance fall-off, before any walls. */
    private static float echoLoudness(Vec3 playerPos, Vec3 sourcePos, float volume) {
        float range = 16f * Math.max(volume, 1f);
        return Math.max(0f, 1f - (float) playerPos.distanceTo(sourcePos) / range);
    }

    /** An echo's copy sits close to the listener, where the distance fall-off barely touches it; undo that small loss. */
    private static float echoFilterGain(float gain, float volume) {
        float range = 16f * Math.max(volume, 1f);
        float placementLoss = Config.getInstance().experimentalReverb ? 1f - (float) AcousticSolver.echoPlacement() / range : 1f;
        return Math.min(1f, gain / Math.max(0.1f, placementLoss));
    }

    /** Wavefront: below this (about -54 dB) a one-off sound is too quiet to be worth playing. */
    private static final float SILENT = 0.002f;

    /** Wavefront: drops sounds that were worked out but not yet started. */
    public static void forgetReadySounds() {
        soundsReady.clear();
        newSoundsInHand.clear();
        waitingBlasts.clear();
    }

    private static void queueSound(SoundInstance newSound) {
        soundsReady.add(newSound);
    }

    public static int processRaysWithAveraging(Level world, Player player,
                                               Vec3 playerEyePos, List<Vec3> rayDirections,
                                               double maxTotalDistance) {
        if (isRaytracing.compareAndSet(false, true)) {
            wavefront.mc.Timings.roundBegins();
            // create tasks
            final ConcurrentLinkedQueue<SoundData> sQ = new ConcurrentLinkedQueue<>(soundQueue);
            soundQueue.clear();
            final ConcurrentLinkedQueue<RedTickableInstance> tQ = new ConcurrentLinkedQueue<>(tickQueue);
            tickQueue.clear();
            final ConcurrentLinkedQueue<RedPermeatedSoundInstance> pTQ = new ConcurrentLinkedQueue<>(permeatedTickQueue);
            permeatedTickQueue.clear();
            try {
                rayTasks = createRayTasks(world, player, playerEyePos, rayDirections, sQ, tQ, pTQ, maxTotalDistance);
            } catch (Throwable t) {
                rayTasks = null;
                isRaytracing.set(false);
                throw t;
            }
        }

        List<CompletableFuture<Void>> tasks = rayTasks;
        if (tasks == null) {
            isRaytracing.set(false);
            return -1;
        }

        // Wait for all ray casting to complete
        if (!CompletableFuture.allOf(tasks.toArray(new CompletableFuture[0])).isDone())
            return -1;
        return 0;
    }

    private static List<CompletableFuture<Void>> createRayTasks(Level world, Player player,
                                                                Vec3 playerEyePos, List<Vec3> rayDirections,
                                                                Queue<SoundData> sq, Queue<RedTickableInstance> tQ, Queue<RedPermeatedSoundInstance> pTQ, double maxTotalDistance) {
        // Reset atomic variables
        reverbStrength.set(0);
        weightedReverbStrength.set(0.0);
        distanceFromWallEcho.set(0.0);
        distanceFromWallEchoDenom.set(0.0);
        reverbDenom.set(0);
        lateReflectionCount.set(0);
        earlyReflectionStrength.set(0.0);
        lateReflectionStrength.set(0.0);
        earlyReflectionCount.set(0);
        outdoorLeak.set(0);
        outdoorLeakDenom.set(0);
        totalRaysHitSurface.set(0);
        totalSurfaceArea.set(0);
        averageAbsorption.set(0.0);

        if (Config.getInstance().wavePhysics) registerSoundsForRound(sq, pTQ);

        // Divide rays into chunks for parallel processing
        int raysPerChunk = Math.max(1, rayDirections.size() / THREAD_POOL_SIZE);
        List<List<Vec3>> rayChunks = new ArrayList<>();

        for (int i = 0; i < rayDirections.size(); i += raysPerChunk) {
            int endIndex = Math.min(i + raysPerChunk, rayDirections.size());
            rayChunks.add(rayDirections.subList(i, endIndex));
        }

        // Submit ray casting tasks
        List<CompletableFuture<Void>> rayTasks = new ArrayList<>();

        for (List<Vec3> rayChunk : rayChunks) {
            CompletableFuture<Void> task = CompletableFuture.runAsync(() -> {
                for (Vec3 direction : rayChunk) {
                    castBouncingRay(world, player, playerEyePos, direction, sq, tQ, pTQ, maxTotalDistance);
                }
            }, getRaycastExecutor());
            rayTasks.add(task);
        }
        return rayTasks;
    }

    /**
     * Wavefront: lists the sounds this round is to look at again: those waiting and those playing.
     * Once a round. (Every ray used to do this, so a round of 2000 rays with 100 sounds playing
     * built and looked up 200,000 entries to end with the same 100.)
     */
    private static void registerSoundsForRound(Queue<SoundData> waiting, Queue<RedPermeatedSoundInstance> playing) {
        for (SoundData sound : waiting) {
            redRaysToTarget.computeIfAbsent(sound, k -> new CopyOnWriteArrayList<>());
        }
        for (RedPermeatedSoundInstance sound : playing) {
            SoundData data = new TickableSoundData(sound, sound.getOriginalPosition(), sound.getSound().toString());
            redRaysToTarget.computeIfAbsent(data, k -> new CopyOnWriteArrayList<>());
        }
    }

    public static void castBouncingRay(Level world, Player player, Vec3 startPos, Vec3 direction,
                                       Queue<SoundData> sQ, Queue<RedTickableInstance> tQ, Queue<RedPermeatedSoundInstance> pTQ, double maxTotalDistance) {
        Vec3 currentPos = startPos;
        Vec3 currentDirection = direction.normalize();
        Vec3 initialDirection = currentDirection.normalize();
        double remainingDistance = maxTotalDistance;
        double totalDistanceTraveled = 0.0;


        if (Config.getInstance().usesPermeationPath())
            castRedRay(world, player, startPos, sQ, tQ, pTQ, totalDistanceTraveled, initialDirection, -1);
        else
            castGreenRay(world, player, startPos, sQ, tQ, pTQ, totalDistanceTraveled, initialDirection, -1);

        for (int bounce = 0; bounce <= Config.getInstance().bounces() && remainingDistance > 0; bounce++) {
            double segmentDistance = Math.min(16.0 * Config.getInstance().rayLength(), remainingDistance);
            Vec3 segmentEnd = currentPos.add(currentDirection.scale(segmentDistance));

            ClipContext raycastContext = new ClipContext(
                    currentPos,
                    segmentEnd,
                    ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE,
                    player
            ) {
                @Override
                public VoxelShape getBlockShape(BlockState blockState, BlockGetter level, BlockPos pos) {
                    if (blockState.getBlock() == Blocks.BARRIER && Config.getInstance().barrierAsAir) {
                        return Shapes.empty();
                    }
                    return super.getBlockShape(blockState, world, pos);
                }
            };;

            BlockHitResult blockHit = world.clip(raycastContext);

            Vec3 actualEnd = segmentEnd;
            boolean hitBlock = false;

            if (blockHit.getType() == HitResult.Type.BLOCK) {
                actualEnd = blockHit.getLocation();
                hitBlock = true;
            }

            double segmentTraveled = currentPos.distanceTo(actualEnd);
            totalDistanceTraveled += segmentTraveled;
            // bounce mult
            totalDistanceTraveled *= 1.0/Config.getInstance().bounceAbsorptionMultiplier; // make it so bounce mult is whatever doesn't get absorbed (hmm realism?!)

            if (hitBlock) {
                if (Config.getInstance().reverb) {
                    BlueRayResult blueRayResult = castBlueRay(world, player, actualEnd, sQ, totalDistanceTraveled, initialDirection, bounce);
                    if (blueRayResult.arrived) { // cast blue ray and if it makes it back to the player
                        // make it update that as initial direction + set totalDistance
                        initialDirection = blueRayResult.directionFromPlayer;
                        totalDistanceTraveled = blueRayResult.distance;
                        totalDistanceTraveled *= 1.0/Config.getInstance().bounceAbsorptionMultiplier; // make it so bounce mult is whatever doesn't get absorbed (hmm realism?!)
                    }
                }
                if (Config.getInstance().usesPermeationPath())
                    castRedRay(world, player, actualEnd, sQ, tQ, pTQ, totalDistanceTraveled, initialDirection, bounce);
                else
                    castGreenRay(world, player, actualEnd, sQ, tQ, pTQ, totalDistanceTraveled, initialDirection, bounce);
            }
            if (hitBlock) {
                Vec3 hitPos = blockHit.getLocation();
                Direction hitSide = blockHit.getDirection();

                Vec3 reflectedDirection = calculateReflection(currentDirection, hitSide);

                currentPos = hitPos.add(reflectedDirection.scale(0.01));
                currentDirection = reflectedDirection;
                remainingDistance -= segmentTraveled;
                totalRaysHitSurface.incrementAndGet();
                outdoorLeakDenom.incrementAndGet();
            } else {
                Vec3 toCenter = player.position().subtract(actualEnd);
                Vec3 normal = toCenter.normalize();
                Vec3 reflectedDirection = calculateReflection(currentDirection, normal);

                currentPos = segmentEnd.add(reflectedDirection.scale(0.01));
                currentDirection = reflectedDirection;
                remainingDistance -= segmentTraveled;

                outdoorLeak.incrementAndGet();
                outdoorLeakDenom.incrementAndGet();
                if (bounce == 0)
                    return;
            }
        }
    }

    private static void castGreenRay(Level world, Player player, Vec3 currentPos, Queue<SoundData> sQ, Queue<RedTickableInstance> tQ, Queue<RedPermeatedSoundInstance> pTQ,
                                     double currentDistance, Vec3 initialDirection, int bounces) {
        for (SoundData soundEntity : sQ) {
            rayHitsByEntity.computeIfAbsent(soundEntity, k -> new CopyOnWriteArrayList<>()); // make sure all sounds are proc'd even if they aren't audible at first (makes discs work lmao)
            Vec3 entityCenter = soundEntity.position;
            double distanceToEntity = currentPos.distanceTo(entityCenter);

            if (distanceToEntity + currentDistance > 16 * soundEntity.sound.getVolume())
                continue;

            ClipContext raycastContext = new ClipContext(
                    currentPos,
                    entityCenter,
                    ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE,
                    player
            );

            BlockHitResult blockHit = world.clip(raycastContext);

            boolean hasLineOfSight = blockHit.getType() != HitResult.Type.BLOCK ||
                    currentPos.distanceTo(blockHit.getLocation()) >= distanceToEntity - 1;

            if (hasLineOfSight) {
                double weight = getWeight(currentDistance,0,distanceToEntity);

                RaycastResult GreenRayResult = new RaycastResult(
                        distanceToEntity,
                        initialDirection,
                        soundEntity
                );

                Vec3 direction = entityCenter.subtract(currentPos);
                Vec3 normalVector = direction.normalize();
                RayHitData hitData = new RayHitData(GreenRayResult, normalVector, weight, 0, bounces);

                rayHitsByEntity.computeIfAbsent(soundEntity, k -> new CopyOnWriteArrayList<>()).add(hitData);
            }
        }

        // Handle tickable sounds
        for (RedTickableInstance soundEntity : tQ) {
            SoundData data = new TickableSoundData(soundEntity, soundEntity.getOriginalPosition(), soundEntity.getSound().toString());
            rayHitsByEntity.computeIfAbsent(data, k -> new CopyOnWriteArrayList<>());

            Vec3 entityCenter = soundEntity.getOriginalPosition();
            double distanceToEntity = currentPos.distanceTo(entityCenter);

            if (distanceToEntity + currentDistance > 16 * soundEntity.getOriginalVolume())
                continue;

            ClipContext raycastContext = new ClipContext(
                    currentPos,
                    entityCenter,
                    ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE,
                    player
            );

            BlockHitResult blockHit = world.clip(raycastContext);

            boolean hasLineOfSight = blockHit.getType() != HitResult.Type.BLOCK ||
                    currentPos.distanceTo(blockHit.getLocation()) >= distanceToEntity - 1;

            if (hasLineOfSight) {
                double weight = getWeight(currentDistance,0,distanceToEntity);

                RaycastResult GreenRayResult = new RaycastResult(
                        distanceToEntity,
                        initialDirection,
                        data
                );

                Vec3 direction = entityCenter.subtract(currentPos);
                Vec3 normalVector = direction.normalize();
                RayHitData hitData = new RayHitData(GreenRayResult, normalVector, weight, 0, bounces);

                rayHitsByEntity.computeIfAbsent(data, k -> new CopyOnWriteArrayList<>()).add(hitData);
            }
        }
    }

    private static BlueRayResult castBlueRay(Level world, Player player, Vec3 currentPos,
                                             Queue<SoundData> entities, double currentDistance,
                                             Vec3 initialDirection, int bounceNumber) {
        Vec3 entityCenter = player.getBoundingBox().getCenter();
        Vec3 toPlayer = entityCenter.subtract(currentPos).normalize();
        Vec3 rayStartPos = currentPos.add(toPlayer.scale(0.1));
        double distanceToEntity = rayStartPos.distanceTo(entityCenter);

        ClipContext raycastContext = new ClipContext(
                rayStartPos,
                entityCenter,
                ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE,
                player
        );

        BlockHitResult blockHit = world.clip(raycastContext);
        boolean hasLineOfSight = blockHit.getType() != HitResult.Type.BLOCK;

        // Analyze surface material at bounce point
        if (bounceNumber <= 2) { // Only for early reflections
            analyzeSurfaceAtPosition(world, currentPos, currentDistance);
        }

        // Calculate early vs late reflections
        double reflectionDelay = currentDistance / SPEED_OF_SOUND_TICKS;
        if (reflectionDelay < 0.05) { // Early reflections (< 50ms)
            earlyReflectionStrength.updateAndGet(current -> current + (hasLineOfSight ? 1.0 : 0.0));
            earlyReflectionCount.incrementAndGet();
        } else { // Late reflections
            lateReflectionStrength.updateAndGet(current -> current + (hasLineOfSight ? 0.6 : 0.0));
            lateReflectionCount.incrementAndGet();
        }

        reverbDenom.incrementAndGet();

        if (hasLineOfSight) {
            distanceFromWallEcho.updateAndGet(current -> current + currentDistance);
            distanceFromWallEchoDenom.updateAndGet(current -> current + 1.0);
            reverbStrength.incrementAndGet();

            // Calculate reflection angle for more accurate reverb
            Vec3 playerToAdjustedPos = rayStartPos.subtract(entityCenter);
            Vec3 reflectionAngle = initialDirection.subtract(toPlayer);
            double angleDeviation = Math.abs(reflectionAngle.length());

            // Weight reverb by reflection quality (direct vs scattered)
            double reflectionQuality = Math.max(0.1, 1.0 - angleDeviation);
            weightedReverbStrength.updateAndGet(current -> current + reflectionQuality);
            return new BlueRayResult(true, playerToAdjustedPos, entityCenter.distanceTo(rayStartPos));
        }

        return new BlueRayResult(false,null, -1);
    }

    private static double getAbsorptionCoeficient(Level world, Vec3 pos) {
        if (!Config.getInstance().useExplosionResistance)
            return 1;
        BlockPos blockPos = new BlockPos(
                (int)Math.floor(pos.x),
                (int)Math.floor(pos.y),
                (int)Math.floor(pos.z)
        );
        BlockState blockState = world.getBlockState(blockPos);

        if (!blockState.isAir()) {
            double absorptionCoefficient = 0.0;
            if(blockState.is(BlockTags.DAMPENS_VIBRATIONS) || blockState.is(BlockTags.OCCLUDES_VIBRATION_SIGNALS))
                absorptionCoefficient = Config.getInstance().maxBlocksPermeated;
            else
                absorptionCoefficient = Math.min(blockState.getBlock().getExplosionResistance()/6,5.0); // deepslate is default 1

            return absorptionCoefficient;
        }
        return 1; // smth went wrong.
    }

    private static void analyzeSurfaceAtPosition(Level world, Vec3 pos, double distance) {
        BlockPos blockPos = new BlockPos((int)pos.x, (int)pos.y, (int)pos.z);
        BlockState blockState = world.getBlockState(blockPos);

        if (!blockState.isAir()) {
            String materialName = blockState.getBlock().getName().getString().toLowerCase();
            ReverbSurfaceData surfaceData = surfaceMaterials.getOrDefault(materialName,
                    surfaceMaterials.get("default")); // SEE I TOLD YOU I HAVE IT IN CODE, I JUST AM WAY TOO LAZY TO MAKE IT ACTUALLY DO SMTH

            if(blockState.is(BlockTags.DAMPENS_VIBRATIONS) || blockState.is(BlockTags.OCCLUDES_VIBRATION_SIGNALS))
                surfaceData.absorptionCoefficient = Config.getInstance().maxBlocksPermeated;
            else
                surfaceData.absorptionCoefficient = Math.min(blockState.getBlock().getExplosionResistance()/6,5.0);

            // Weight by distance (closer surfaces have more impact)
            double distanceWeight = 1.0 / Math.max(distance, 1.0);

            averageAbsorption.updateAndGet(current -> current + (surfaceData.absorptionCoefficient * distanceWeight));
            totalSurfaceArea.updateAndGet(current -> current + 1); // Simplified surface area counting
        }
    }

    // Enhanced reverb calculation method
    public static EnhancedReverbData calculateEnhancedReverb() {
        double totalSurface = totalSurfaceArea.get();
        double avgAbsorption = totalSurface > 0 ? averageAbsorption.get() / totalSurface : 0.05;
        double volume = Math.pow((double) distanceFromWallEcho.get() / (double) distanceFromWallEchoDenom.get(),3); // just assume cube room.
        double surfaceToVolRatio = surfaceToVolumeRatio.get();

        // Calculate RT60 using Sabine's formula: RT60 = 0.161 * V / A
        // Where V is volume and A is total absorption
        double totalAbsorption = totalSurface * avgAbsorption;
        double rt60 = totalAbsorption > 0 ? (0.161 * volume) / totalAbsorption : 0.0;

        // Early reflection delay based on room size
        double roomRadius = Math.cbrt(volume * 3.0 / (4.0 * Math.PI)); // Sphere equivalent radius
        double earlyReflectionDelay = roomRadius / SPEED_OF_SOUND_TICKS;

        // Late reflection strength
        double earlyStrength = earlyReflectionCount.get() > 0 ?
                earlyReflectionStrength.get() / earlyReflectionCount.get() : 0.0;
        double lateStrength = lateReflectionCount.get() > 0 ?
                lateReflectionStrength.get() / lateReflectionCount.get() : 0.0;

        // Determine acoustic profile
        String acousticProfile = determineAcousticProfile(avgAbsorption, surfaceToVolRatio, volume);

        // Determine if indoors (high surface to volume ratio indicates enclosed space)
        boolean isIndoors = (double) outdoorLeak.get() / outdoorLeakDenom.get() < 0.05;

        return new EnhancedReverbData(rt60, earlyReflectionDelay, lateStrength,
                roomRadius, avgAbsorption, acousticProfile, isIndoors);
    }

    // I could use this later:tm: for better baselines for the dynamic reverb, but then it wouldn't be seemeless, so u get to stay in the codebase.
    // Unused tho
    private static String determineAcousticProfile(double absorption, double surfaceToVolRatio, double volume) {
        if (volume > 10000) return "cathedral"; // Large reverberant space
        if (absorption > 0.6) return "padded_room"; // Highly absorptive
        if (absorption < 0.1 && surfaceToVolRatio < 0.3) return "gymnasium"; // Hard surfaces, large space
        if (surfaceToVolRatio > 1.0) return "small_room"; // Cramped space
        if (absorption > 0.3) return "living_room"; // Mixed materials
        return "generic_room";
    }

    /** Wavefront: how many rounds of rays have finished. The reverb is worked out once after each (see OpenALEffectsHandler.reverbTick). */
    private static volatile long completedRounds = 0;

    public static long completedRounds() {
        return completedRounds;
    }

    // Reverb getters
    public static EnhancedReverbData getEnhancedReverbData() {
        return calculateEnhancedReverb();
    }

    public static double getWeightedReverbStrength() {
        return weightedReverbStrength.get();
    }

    public static double getEarlyReflectionRatio() {
        int totalEarly = earlyReflectionCount.get();
        int totalLate = lateReflectionCount.get();
        int total = totalEarly + totalLate;
        return total > 0 ? (double) totalEarly / total : 0.0;
    }

    private static void castRedRay(Level world, Player player, Vec3 currentPos, Queue<SoundData> sQ,  Queue<RedTickableInstance> tQ, Queue<RedPermeatedSoundInstance> pTQ,
                                   double currentDistance, Vec3 initialDirection, int bounces) {
        // Wavefront mode: each sound is solved once in playMuffled (walls + bending round edges), and
        // the sounds to look at were listed when the round began (registerSoundsForRound). The rays
        // only drive the reverb.
        if (Config.getInstance().wavePhysics) return;
        for (SoundData soundEntity : sQ) {
//            rayHitsByEntity.computeIfAbsent(soundEntity, k -> new CopyOnWriteArrayList<>()); // make sure all sounds are proc'd even if they aren't audible at first (makes discs work lmao)
            redRaysToTarget.computeIfAbsent(soundEntity, k -> new CopyOnWriteArrayList<>());
            Vec3 entityCenter = soundEntity.position;
            double distanceToEntity = currentPos.distanceTo(entityCenter);

            if (distanceToEntity + currentDistance > Config.getInstance().rayLength() * 16)
                continue;

            double blockCount = countBlocksBetween(world, currentPos, entityCenter, player);

            double weight = getWeight(currentDistance,blockCount,distanceToEntity);
            double permeationAbsorption = Math.pow(Config.getInstance().permeationAbsorption, blockCount);
            weight *= permeationAbsorption;

            RaycastResult rayResult = new RaycastResult(
                    distanceToEntity,
                    initialDirection,
                    soundEntity
            );
            Vec3 direction = entityCenter.subtract(currentPos);
            Vec3 normalVector = direction.normalize();
            RayHitData hitData = new RayHitData(rayResult, normalVector, weight, permeationAbsorption, bounces);

//            if (blockCount == 0) {
//                rayHitsByEntity.computeIfAbsent(soundEntity, k -> new CopyOnWriteArrayList<>()).add(hitData);
//            }

            redRaysToTarget.computeIfAbsent(soundEntity, k -> new CopyOnWriteArrayList<>()).add(hitData);
        }
        for (RedPermeatedSoundInstance soundEntity : pTQ) {
            SoundData data = new TickableSoundData(soundEntity, soundEntity.getOriginalPosition(), soundEntity.getSound().toString());
//            redRaysToTarget.computeIfAbsent(data, k -> new CopyOnWriteArrayList<>());

            Vec3 entityCenter = soundEntity.getOriginalPosition();
            double distanceToEntity = currentPos.distanceTo(entityCenter);

            if (distanceToEntity + currentDistance > Config.getInstance().rayLength() * 16)
                continue;

            double blockCount = countBlocksBetween(world, currentPos, entityCenter, player);

            double weight = getWeight(currentDistance, blockCount, distanceToEntity);
            double permeationAbsorption = Math.pow(Config.getInstance().permeationAbsorption, blockCount);
            weight *= permeationAbsorption;

            RaycastResult rayResult = new RaycastResult(
                    distanceToEntity,
                    initialDirection,
                    data
            );
            Vec3 direction = entityCenter.subtract(currentPos);
            Vec3 normalVector = direction.normalize();
            RayHitData hitData = new RayHitData(rayResult, normalVector, weight, permeationAbsorption, bounces);
            redRaysToTarget.computeIfAbsent(data, k -> new CopyOnWriteArrayList<>()).add(hitData);
        }
    }

    private static double getWeight(double currentDistance, double blockCount, double distanceToEntity) {
        double permeationAbsorption = Math.pow(Config.getInstance().permeationAbsorption, blockCount); // 0.7 is how much it'll lower the gain by, keep in mind the muffle fx is still seperate
        double weight;
        if (Config.getInstance().attenuationType == RedsAttenuationType.INVERSE_SQUARE)
            weight = permeationAbsorption / (Math.max(distanceToEntity + currentDistance, 0.1) * Math.max(distanceToEntity + currentDistance, 0.1));
        else if (Config.getInstance().attenuationType == RedsAttenuationType.LINEAR)
            weight = permeationAbsorption / Math.max(distanceToEntity + currentDistance, 0.1);
        else if (Config.getInstance().attenuationType == RedsAttenuationType.VERCIDIUM_INVERSE_SQUARE)
            weight = permeationAbsorption / (Math.max(distanceToEntity + currentDistance, 0.1) * Math.max(distanceToEntity + currentDistance, 0.1));
        else if (Config.getInstance().attenuationType == RedsAttenuationType.VERCIDIUM_LINEAR)
            weight = permeationAbsorption / (Math.max(distanceToEntity + currentDistance, 0.1) * Math.max(distanceToEntity + currentDistance, 0.1));
        else
            weight = 0;
        return weight;
    }

    // Helper method to calculate weighted averages for a single entity
    private static AveragedSoundData calculateWeightedAverages(SoundData entity, List<RayHitData> rayHits) {
        double totalWeight = 0.0;
        double weightedDistanceSum = 0.0;
        double weightedMuffleSum = 0.0;
        Vec3 weightedDirectionSum = Vec3.ZERO;

        // Calculate weighted sums
        for (RayHitData rayHit : rayHits) {
            double weight = rayHit.weight;
            totalWeight += weight;

            // Weighted distance
            weightedDistanceSum += rayHit.rayResult.totalDistance * weight;
            weightedMuffleSum += rayHit.muffleFac * weight;

            // Weighted direction (using initial ray direction)
            Vec3 weightedDirection = rayHit.rayResult.initialDirection.scale(weight);
            weightedDirectionSum = weightedDirectionSum.add(weightedDirection);
        }

        if (totalWeight == 0.0)
            return new AveragedSoundData(entity, weightedDirectionSum, weightedDistanceSum,
                    totalWeight, rayHits.size(), rayHits);
        // Calculate averages
        double averageDistance = weightedDistanceSum / totalWeight;
        Vec3 averageDirection = weightedDirectionSum.scale(1.0 / totalWeight).normalize();

        return new AveragedSoundData(entity, averageDirection, averageDistance,
                totalWeight, rayHits.size(), rayHits, weightedMuffleSum / totalWeight);
    }

    public static double countBlocksBetween(Level world, Vec3 start, Vec3 end, Player player) {
        double totalDistanceInBlocks = 0;
        Vec3 currentStart = start;

        // Calculate the block position that contains the end point
        BlockPos endBlockPos = new BlockPos((int) Math.floor(end.x), (int) Math.floor(end.y), (int) Math.floor(end.z));

        while (totalDistanceInBlocks < Config.getInstance().maxBlocksPermeated) {
            // Cast a ray from current position to the end point
            ClipContext context = new ClipContext(
                    currentStart,
                    end,
                    ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE,
                    player
            ) {
                @Override
                public VoxelShape getBlockShape(BlockState blockState, BlockGetter level, BlockPos pos) {
                    if (blockState.getBlock() == Blocks.BARRIER && Config.getInstance().barrierAsAir) {
                        return Shapes.empty();
                    }
                    return super.getBlockShape(blockState, world, pos);
                }
            };

            BlockHitResult hit = world.clip(context);

            // If we didn't hit anything or reached the end, we're done
            if (hit.getType() != HitResult.Type.BLOCK) {
                break;
            }

            BlockPos hitBlockPos = hit.getBlockPos();
            BlockState blockState = world.getBlockState(hitBlockPos);

            // If we hit the block that contains the end position, break
            if (hitBlockPos.equals(endBlockPos)) {
                break;
            }

            // Calculate the distance traveled through this specific block
            Vec3 direction = end.subtract(currentStart).normalize();

            // Get the block's bounding box
            VoxelShape blockShape = blockState.getShape(world, hitBlockPos);
            AABB blockBounds;
            if (!blockShape.isEmpty()) {
                blockBounds = blockShape.bounds().move(hitBlockPos);
            } else {
                blockBounds = new AABB(
                        hitBlockPos.getX(), hitBlockPos.getY(), hitBlockPos.getZ(),
                        hitBlockPos.getX() + 1, hitBlockPos.getY() + 1, hitBlockPos.getZ() + 1
                );
            }

            if(blockBounds.contains(end)) { // shouldn't but im kinda just hoping something works atp
                break;
            }

            // Find the exit point by moving along the ray direction until we're outside the block
            Vec3 exitPoint = hit.getLocation();
            double step = Config.getInstance().permeationStepSize; // Small step size for precision

            while (blockBounds.contains(exitPoint)) {
                exitPoint = exitPoint.add(direction.scale(step));
            }

            // Check if we've passed the end point
            if (currentStart.distanceTo(start) >= end.distanceTo(start)) {
                break;
            }

            // Calculate distance traveled within this block
            double distanceInBlock = hit.getLocation().distanceTo(exitPoint);
            double absorptionIndex = getAbsorptionCoeficient(world,hit.getLocation());
            totalDistanceInBlocks += distanceInBlock * absorptionIndex;


            // Add a small buffer to ensure we're clearly outside
            currentStart = exitPoint.add(direction.scale(0.01));
        }
        return totalDistanceInBlocks;
    }

    public static boolean hasLineOfSight(Level world, Player player, SoundInstance sound) {
        if (sound instanceof RedTickableInstance)
            return countBlocksBetween(world,player.getEyePosition(), ((RedTickableInstance) sound).getOriginalPosition(), player) == 0;
        return countBlocksBetween(world,player.getEyePosition(),new Vec3(sound.getX(),sound.getY(),sound.getZ()),player) == 0;
    }

    public static Vec3 calculateReflection(Vec3 incident, Direction hitSide) {
        //? if >=1.21.2 {
        Vec3 normal = Vec3.atLowerCornerOf(hitSide.getUnitVec3i());
        //?} else {
        /*Vec3 normal = Vec3.atLowerCornerOf(hitSide.getNormal());
        *///?}

        // Reflection formula: R = I - 2(I·N)N
        // Where I is incident vector, N is normal, R is reflected vector
        double dotProduct = incident.dot(normal);
        return incident.subtract(normal.scale(2 * dotProduct));
    }

    public static Vec3 calculateReflection(Vec3 incident, Vec3 normal) {
        // Reflection formula: R = I - 2(I·N)N
        // Where I is incident vector, N is normal, R is reflected vector
        double dotProduct = incident.dot(normal);
        return incident.subtract(normal.scale(2 * dotProduct));
    }

    public static Vec3[] generateRayDirections() {
        // Generate directions in a roughly spherical pattern
        // Using fibonacci sphere for even distribution
        int numRays = Config.getInstance().rays();
        Vec3[] directions = new Vec3[numRays];

        double goldenRatio = (1 + Math.sqrt(5)) / 2;

        for (int i = 0; i < numRays; i++) {
            double theta = 2 * Math.PI * i / goldenRatio;
            double phi = Math.acos(1 - 2.0 * (i + 0.5) / numRays);

            double x = Math.sin(phi) * Math.cos(theta);
            double y = Math.cos(phi);
            double z = Math.sin(phi) * Math.sin(theta);

            directions[i] = new Vec3(x, y, z);
        }

        return directions;
    }

    // Utility methods to get atomic values safely
    public static double getDistanceFromWallEcho() {
        return distanceFromWallEcho.get();
    }

    public static double getDistanceFromWallEchoDenom() {
        return distanceFromWallEchoDenom.get();
    }

    public static int getReverbStrength() {
        return reverbStrength.get();
    }

    public static int getReverbDenom() {
        return reverbDenom.get();
    }

    public static int getOutdoorLeak() {
        return outdoorLeak.get();
    }

    public static int getOutdoorLeakDenom() {
        return outdoorLeakDenom.get();
    }

    // I was told that cleanup is neccessary when using threads, but idk where to put this lmao]
    // this is prolly not a good thing... #burnthevibecoder
    public static synchronized void shutdown() {
        rayTasks = null;
        soundTasks = null;
        soundsReady.clear();
        newSoundsInHand.clear();
        waitingBlasts.clear();
        isRaytracing.set(false);
        try {
            raycastExecutor.shutdown();
            soundProcessingExecutor.shutdown();
            newSoundExecutor.shutdown();

            if (!raycastExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                raycastExecutor.shutdownNow();
            }

            if (!soundProcessingExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                soundProcessingExecutor.shutdownNow();
            }

            if (!newSoundExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                newSoundExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            raycastExecutor.shutdownNow();
            soundProcessingExecutor.shutdownNow();
            newSoundExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}