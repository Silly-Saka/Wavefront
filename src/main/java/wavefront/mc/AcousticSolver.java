package wavefront.mc;

import com.redsmods.wavefront.WavefrontMod;
import com.redsmods.wavefront.config.Config;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import wavefront.acoustics.Ridge;
import wavefront.acoustics.AcousticDatabase;
import wavefront.acoustics.AcousticMaterial;
import wavefront.acoustics.AirAbsorption;
import wavefront.acoustics.Aperture;
import wavefront.acoustics.Bands;
import wavefront.acoustics.BassField;
import wavefront.acoustics.BassMix;
import wavefront.acoustics.Echo;
import wavefront.acoustics.MediaPath;
import wavefront.acoustics.Medium;
import wavefront.acoustics.Occlusion;
import wavefront.acoustics.PathFinder;
import wavefront.acoustics.Propagation;
import wavefront.acoustics.StructureBorne;
import wavefront.acoustics.VoxelLine;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Works out how a sound reaches the listener in the Minecraft world: what the blocks in the
 * way do to it, and which openings and edges it can bend round. This class is the bridge
 * between Minecraft and the game-independent maths in {@code wavefront.acoustics}.
 */
public final class AcousticSolver {
    private AcousticSolver() {}

    /** What to do with a sound: where it should appear to be, and its filter settings. */
    public static final class Solved {
        public final Vec3 position;
        /** Overall volume factor from occlusion and diffraction, 0..1. */
        public final float gain;
        /** Extra bass factor, 0..1. */
        public final float gainLF;
        /** Extra treble factor, 0..1. */
        public final float gainHF;
        /** Length of the path the sound effectively travelled, in blocks. */
        public final float pathLength;
        /** How long the sound took to arrive, in seconds. Shorter than the path suggests if part of it was under water. */
        public final float seconds;

        public Solved(Vec3 position, float gain, float gainLF, float gainHF, float pathLength, float seconds) {
            this.position = position;
            this.gain = gain;
            this.gainLF = gainLF;
            this.gainHF = gainHF;
            this.pathLength = pathLength;
            this.seconds = seconds;
        }

        /**
         * True if time ran out before the search for ways round obstacles finished, so the sound
         * may come out quieter than it should. A sound that is already playing ignores such a
         * result and keeps what it had.
         */
        public boolean partial = false;
        /**
         * Extra bass to play on the bass channel, as a factor of the sound's unblocked loudness.
         * Above 0 when the bass should be louder than the rest of the sound, which the main
         * filter cannot do: behind walls, round corners, and in small hard rooms.
         */
        public float bassSend = 0f;
        /** True if the wave simulation supplied the bass for this result. */
        public boolean waveBass = false;
        /** True if something stands in the straight line between the sound and the listener. */
        public boolean blocked = false;
        /** True if part of the sound came through the blocks themselves. */
        public boolean throughBlocks = false;
        /** Where on a surface that part comes out, or null. */
        public Vec3 thudFrom = null;
    }

    private static final String DATABASE_RESOURCE = "/assets/wavefront/acoustics/acoustic_materials.json";
    private static final String OVERRIDE_FILE = "wavefront/acoustic_materials.json";

    private static volatile AcousticDatabase database;
    private static volatile boolean databaseFailed = false;
    private static final Map<Block, BlockInfo> blockInfo = new ConcurrentHashMap<>();

    /** What the database says about one kind of block. */
    static final class BlockInfo {
        final AcousticMaterial material;
        /** -1: use the collision shape. 0: ignore the block. Between: fraction of the cell that is solid. */
        final double fill;

        BlockInfo(AcousticMaterial material, double fill) {
            this.material = material;
            this.fill = fill;
        }

        boolean ignored() {
            return fill == 0;
        }

        boolean partlyOpen() {
            return fill > 0 && fill < 1;
        }
    }

    // ------------------------------------------------------------------ database

    /** Loads the block database, preferring a user file in the config folder over the built-in one. */
    public static AcousticDatabase database() {
        AcousticDatabase db = database;
        if (db != null || databaseFailed) return db;
        synchronized (AcousticSolver.class) {
            if (database != null || databaseFailed) return database;
            try {
                Path override = Common.configDir().resolve(OVERRIDE_FILE);
                if (Files.isRegularFile(override)) {
                    try (Reader r = Files.newBufferedReader(override, StandardCharsets.UTF_8)) {
                        database = AcousticDatabase.load(r);
                        WavefrontMod.DEBUG_LOGGER.info("Loaded acoustic database from {}", override);
                    }
                } else {
                    try (InputStream in = AcousticSolver.class.getResourceAsStream(DATABASE_RESOURCE)) {
                        if (in == null) throw new IllegalStateException("Missing " + DATABASE_RESOURCE);
                        database = AcousticDatabase.load(new InputStreamReader(in, StandardCharsets.UTF_8));
                    }
                }
                blockInfo.clear();
                Weathering.clear();
            } catch (Exception e) {
                databaseFailed = true;
                WavefrontMod.DEBUG_LOGGER.error("Could not load the acoustic database; physics mode is off", e);
            }
            return database;
        }
    }

    private static volatile boolean guessedOpenness = true;

    static BlockInfo info(AcousticDatabase db, BlockState state) {
        Block block = state.getBlock();
        boolean guess = Config.getInstance().autoOpenness;
        if (guess != guessedOpenness) { // the setting was changed: what was worked out with the old one no longer holds
            guessedOpenness = guess;
            blockInfo.clear();
        }
        BlockInfo cached = blockInfo.get(block);
        if (cached != null) return cached;

        String id = BuiltInRegistries.BLOCK.getKey(block).toString();
        AcousticMaterial material = db.materialForBlock(id);
        double fill = db.fillForBlock(id);
        if (db.isNonPhysical(id)) fill = 0;

        boolean unknown = material == null;
        if (material == null) {
            // A block the database has never heard of (usually from another mod): try its tags,
            // then guess from the sound it makes when you walk on it.
            for (Map.Entry<String, String> e : db.tagFallbacks().entrySet()) {
                TagKey<Block> tag = Common.blockTag(e.getKey());
                if (tag != null && state.is(tag)) {
                    material = db.material(e.getValue());
                    break;
                }
            }
            if (material == null) material = db.material(materialFromSounds(state));
            if (material == null) material = db.fallbackMaterial();
        }
        if (unknown && guess && fill < 0 && !material.name.equals("glass") && WavefrontMod.CLIENT) { // (a server has no textures)
            // Guess how open it is from how much of its texture is see-through. Glass is see-through and shut.
            Double open = TextureOpenness.of(block);
            if (open == null) return new BlockInfo(material, fill); // not looked at yet: go by its shape this once
            fill = AcousticDatabase.fillFromOpenTexture(open);
        }
        BlockInfo result = new BlockInfo(material, fill);
        blockInfo.put(block, result);
        return result;
    }

    /** A guess at what an unknown block is made of, from the sounds it makes when walked on and broken. */
    //? if >=26.4 {
    /*private static String materialFromSounds(BlockState state) {
        var sounds = state.getSounds().orElse(null);
        if (sounds == null) return AcousticDatabase.FALLBACK_MATERIAL;
        if (sounds == net.minecraft.world.level.block.sounds.BlockSoundSets.WOOD) return "wood_planks";
        if (sounds == net.minecraft.world.level.block.sounds.BlockSoundSets.WOOL) return "wool";
        if (sounds == net.minecraft.world.level.block.sounds.BlockSoundSets.GLASS) return "glass";
        if (sounds == net.minecraft.world.level.block.sounds.BlockSoundSets.METAL) return "iron";
        if (sounds == net.minecraft.world.level.block.sounds.BlockSoundSets.SAND) return "sand";
        if (sounds == net.minecraft.world.level.block.sounds.BlockSoundSets.GRAVEL) return "gravel";
        if (sounds == net.minecraft.world.level.block.sounds.BlockSoundSets.SNOW) return "snow";
        if (sounds == net.minecraft.world.level.block.sounds.BlockSoundSets.GRASS) return "packed_earth";
        return AcousticDatabase.FALLBACK_MATERIAL;
    }
    *///?} else {
    private static String materialFromSounds(BlockState state) {
        net.minecraft.world.level.block.SoundType type = state.getSoundType();
        if (type == net.minecraft.world.level.block.SoundType.WOOD) return "wood_planks";
        if (type == net.minecraft.world.level.block.SoundType.WOOL) return "wool";
        if (type == net.minecraft.world.level.block.SoundType.GLASS) return "glass";
        if (type == net.minecraft.world.level.block.SoundType.METAL) return "iron";
        if (type == net.minecraft.world.level.block.SoundType.SAND) return "sand";
        if (type == net.minecraft.world.level.block.SoundType.GRAVEL) return "gravel";
        if (type == net.minecraft.world.level.block.SoundType.SNOW) return "snow";
        if (type == net.minecraft.world.level.block.SoundType.GRASS) return "packed_earth";
        return AcousticDatabase.FALLBACK_MATERIAL;
    }
    //?}

    // ------------------------------------------------------------------ solving

    /**
     * Works out how the sound at {@code source} reaches {@code listener}.
     * Safe to call from the mod's worker threads (it only reads the world, as the ray caster does).
     */
    public static Solved solve(Level level, net.minecraft.world.entity.Entity player, Vec3 listener, Vec3 source) {
        return solve(level, player, listener, source, 0L);
    }

    /** A recent result, kept briefly so that sounds from the same spot need not all be worked out separately. */
    private record Recent(Solved result, Vec3 source, Vec3 listener, double coupling, long at) {}

    private static final Map<Long, Recent> recent = new ConcurrentHashMap<>();
    private static final long RECENT_NANOS = 1_000_000_000L;
    private static final double RECENT_LISTENER_MOVE_SQ = 0.5 * 0.5;

    /**
     * As {@link #solve}, but reuses a result from the last second if it was for the same source
     * spot and the listener has moved less than half a block since. A note block firing over
     * and over, with several of its notes still ringing, is then worked out once instead of
     * once per note. Two threads asking about the same spot share one calculation.
     *
     * @param deadline a moment (System.nanoTime) after which searching stops, or 0 for no limit
     */
    public static Solved solveShared(Level level, net.minecraft.world.entity.Entity player, Vec3 listener, Vec3 source, long deadline) {
        return solveShared(level, player, listener, source, deadline, 0.0);
    }

    /** @param coupling how much of the sound goes into the block it touches (see {@link StructureBorne#coupling}) */
    public static Solved solveShared(Level level, net.minecraft.world.entity.Entity player, Vec3 listener, Vec3 source, long deadline, double coupling) {
        if (WavefrontMod.CLIENT) {
            // On a server that works out sounds for its players: its answer, once it has come.
            Solved fromServer = ServerSolves.find(source, listener);
            if (fromServer != null) return fromServer;
        }
        long key = BlockPos.asLong((int) Math.floor(source.x * 4), (int) Math.floor(source.y * 4), (int) Math.floor(source.z * 4));
        if (recent.size() > 512) {
            long cutoff = System.nanoTime() - 5 * RECENT_NANOS;
            recent.values().removeIf(r -> r.at() < cutoff);
        }
        return recent.compute(key, (k, old) -> {
            long now = System.nanoTime();
            if (old != null && !old.result().partial && now - old.at() < RECENT_NANOS && old.coupling() == coupling
                    && old.source().distanceToSqr(source) < 0.1 && old.listener().distanceToSqr(listener) < RECENT_LISTENER_MOVE_SQ) {
                return old;
            }
            return new Recent(solve(level, player, listener, source, deadline, coupling), source, listener, coupling, now);
        }).result();
    }

    /**
     * @param deadline a moment (System.nanoTime) after which the search for ways round obstacles
     *                 stops, or 0 for no limit. A result cut short this way is marked partial.
     */
    public static Solved solve(Level level, net.minecraft.world.entity.Entity player, Vec3 listener, Vec3 source, long deadline) {
        return solve(level, player, listener, source, deadline, 0.0);
    }

    /** @param coupling how much of the sound goes into the block it touches; 0 for sounds that only move air */
    public static Solved solve(Level level, net.minecraft.world.entity.Entity player, Vec3 listener, Vec3 source, long deadline, double coupling) {
        float straight = (float) listener.distanceTo(source);
        AcousticDatabase db = database();
        if (db == null || straight < 0.05f) return new Solved(source, 1f, 1f, 1f, straight, straight / 343f);

        Config cfg = Config.getInstance();
        db.setWallStrength(cfg.wallStrength);
        OwnBlock sourceCell = OwnBlock.of(level, source);

        double[] lis = {listener.x, listener.y, listener.z};
        double[] src = {source.x, source.y, source.z};
        List<Propagation.Arrival> arrivals = Propagation.list();

        boolean vacuum = wavefront.acoustics.Atmosphere.vacuum();
        boolean[] touchedFluid = {false};
        Occlusion direct = traceDirect(level, db, listener, source, sourceCell, touchedFluid);
        double[] throughWalls = direct.energy();
        // Water and lava only need working out when some of it is actually in the way.
        Medium listenerIn = cfg.water ? mediumAt(level, db, new BlockPos.MutableBlockPos(), listener.x, listener.y, listener.z) : Medium.AIR;
        boolean wet = cfg.water && (touchedFluid[0] || isFluid(listenerIn)
                || isFluid(mediumAt(level, db, new BlockPos.MutableBlockPos(), source.x, source.y, source.z)));
        Propagation.Arrival straightArrival = Propagation.straight(src, straight, throughWalls);
        // Hills past the loaded chunks, for sounds from far away (only known with Distant Horizons).
        Ridge.Crossing hills = WavefrontMod.CLIENT && cfg.farTerrain && !vacuum && straight > FAR_TERRAIN_FROM
                ? FarTerrain.crossing(level, listener, source) : null;
        if (hills != null) straightArrival = overHills(straightArrival, hills, listener, source, straight);
        if (wet) applyMedia(level, db, cfg, straightArrival, src, lis);
        arrivals.add(straightArrival);
        if (!direct.blocked() && hills == null && !vacuum) { // in plain view
            if (WavefrontMod.CLIENT && Visualiser.wantsPaths()) Visualiser.record(source, listener, false, null, null);
            return finish(level, listener, lis, src, arrivals, cfg, listenerIn, wet, null);
        }
        List<double[][]> drawn = WavefrontMod.CLIENT && Visualiser.wantsPaths() ? new java.util.ArrayList<>() : null;

        // Only look for ways round when the walls take away a meaningful amount (more than about 6 dB).
        double midThrough = (throughWalls[3] + throughWalls[4] + throughWalls[5]) / 3.0;
        boolean partial = false;
        if (cfg.diffraction && midThrough < 0.25 && straight <= cfg.bendRange()) {
            // No time left this round: leave the search out and say so.
            partial = deadline != 0L && System.nanoTime() > deadline;
        }
        if (cfg.diffraction && midThrough < 0.25 && straight <= cfg.bendRange() && !partial && !vacuum) {
            WorldView view = new WorldView(level, player, db, sourceCell);
            int margin = Math.max(6, Math.min(16, (int) (straight / 2) + 4));
            PathFinder finder = new PathFinder(view, cfg.searchBudget()).deadline(deadline);
            List<PathFinder.Route> routes = finder.findRoutes(src, lis, cfg.routes(), margin);
            partial = finder.timedOut();
            for (PathFinder.Route route : routes) {
                if (route.bends == 0) continue; // a clear straight line is already covered above
                if (drawn != null) drawn.add(route.points);
                // A doorway or small hole can only pass the sound that lands on it.
                Aperture.Opening opening = cfg.openingSize ? Aperture.tightest(view, route) : null;
                Propagation.Arrival arrival = Propagation.diffracted(route, straight, opening);
                if (cfg.diffractionStrength != 1f) {
                    for (int b = 0; b < Bands.COUNT; b++) {
                        arrival.energy[b] = Math.pow(arrival.energy[b], cfg.diffractionStrength);
                    }
                }
                if (wet) applyMedia(level, db, cfg, arrival, route.points);
                arrivals.add(arrival);
            }
        }

        // Sound through the blocks themselves: a step, a piston or a blast behind a wall or floor.
        Propagation.Arrival throughBlocks = null;
        StructureBorne.Path solidPath = null;
        if (cfg.structureBorne && coupling > 0 && cfg.structureStrength > 0 && !wet
                && !(deadline != 0L && System.nanoTime() > deadline && !vacuum)) {
            int range = Math.max(4, Math.min(64, cfg.structureRange));
            WorldView solids = new WorldView(level, player, db, sourceCell);
            solidPath = StructureBorne.find(solids, src, lis, coupling * cfg.structureStrength, Math.min(20000, range * range * 6), range);
            if (solidPath != null) {
                throughBlocks = new Propagation.Arrival(solidPath.energy, solidPath.solidLength + solidPath.airLength, solidPath.from);
                throughBlocks.seconds = solidPath.seconds;
                throughBlocks.airLength = solidPath.airLength;
                arrivals.add(throughBlocks);
            }
        }
        if (drawn != null) Visualiser.record(source, listener, true, drawn, solidPath);
        if (vacuum) {
            // No air: only what comes through solid blocks is heard (and that through the
            // listener's own contact with them).
            arrivals.clear();
            if (throughBlocks == null) {
                Solved silent = new Solved(source, 0f, 0f, 0f, straight, straight / (float) wavefront.acoustics.Atmosphere.speed());
                silent.blocked = true;
                return silent;
            }
            arrivals.add(throughBlocks);
        }

        Solved result = finish(level, listener, lis, src, arrivals, cfg, listenerIn, wet, throughBlocks);
        result.partial = partial;
        result.blocked = true;
        result.throughBlocks = throughBlocks != null;
        if (solidPath != null) result.thudFrom = new Vec3(solidPath.from[0], solidPath.from[1], solidPath.from[2]);
        return result;
    }

    /** Sounds closer than this never reach past the loaded chunks, in blocks. */
    private static final float FAR_TERRAIN_FROM = 24f;

    /** The straight arrival bent over the hills between: longer, quieter and duller, and heard from the nearest top. */
    private static Propagation.Arrival overHills(Propagation.Arrival straight, Ridge.Crossing hills, Vec3 listener, Vec3 source, double length) {
        double[] loss = hills.lossDb();
        double[] energy = new double[Bands.COUNT];
        for (int b = 0; b < Bands.COUNT; b++) energy[b] = straight.energy[b] * Bands.dbToEnergy(loss[b]);
        double dx = source.x - listener.x, dz = source.z - listener.z;
        double flat = Math.max(1e-6, Math.sqrt(dx * dx + dz * dz));
        double f = hills.nearestAlong / flat;
        double[] top = {listener.x + dx * f, hills.nearestHeight, listener.z + dz * f};
        return new Propagation.Arrival(energy, length + hills.detour, top);
    }

    /** Lets the air take its share from every arrival, then merges them into one result. */
    private static Solved finish(Level level, Vec3 listener, double[] lis, double[] src, List<Propagation.Arrival> arrivals,
                                 Config cfg, Medium listenerIn, boolean wet, Propagation.Arrival throughBlocks) {
        for (Propagation.Arrival arrival : arrivals) {
            AirAbsorption.apply(arrival.energy, arrival.airLength, cfg.airAbsorptionStrength);
        }
        Propagation.Result r = Propagation.combine(lis, src, arrivals);
        Vec3 apparent = new Vec3(r.apparentPosition[0], r.apparentPosition[1], r.apparentPosition[2]);
        double gainHF = isFluid(listenerIn) ? r.gainHF * submergedTreble(cfg) : r.gainHF;
        float pathLength = (float) listener.distanceTo(apparent);
        if (!cfg.waveBass && !cfg.fullBass) {
            return new Solved(apparent, (float) r.gain, (float) r.gainLF, (float) gainHF, pathLength, (float) r.seconds);
        }

        // Bass. The wave simulation is for sound in air, so anything touching water keeps the wall figures.
        double[] wave = null, usual = null;
        if (cfg.waveBass && !wet && WavefrontMod.CLIENT) { // (the wave grid lives in the player's game)
            BassLayer.want();
            BassField field = BassLayer.fieldFor(level, listener);
            if (field != null) {
                wave = field.sample(src[0], src[1], src[2]);
                usual = field.usual(src[0], src[1], src[2]);
            }
        }
        Propagation.Arrival straight = arrivals.get(0);
        double[] solidBass = null;
        if (throughBlocks != null) {
            double scale = (pathLength / throughBlocks.length) * (pathLength / throughBlocks.length);
            solidBass = new double[]{throughBlocks.energy[0] * scale, throughBlocks.energy[1] * scale};
        }
        BassMix.Result bass = BassMix.mix(r, straight.energy, straight.length, pathLength, wave, usual, solidBass, cfg.waveStrength);
        Solved solved = new Solved(apparent, (float) r.gain, (float) bass.gainLF, (float) gainHF, pathLength, (float) r.seconds);
        if (cfg.fullBass) solved.bassSend = (float) bass.send;
        solved.waveBass = bass.usedWave;
        return solved;
    }

    // ------------------------------------------------------------------ water and lava

    /** How finely a path is sampled for what it passes through, in blocks. */
    private static final double MEDIA_STEP = 0.25;
    private static final int MEDIA_MAX_SAMPLES = 512;
    /**
     * Treble lost with the head under water, in dB, at a Submerged Hearing setting of 1. People
     * hear under water through the bones of the skull, and measured sensitivity is best around
     * 500 to 1000 Hz instead of 3 to 4 kHz. The size of the cut is an estimate from that shift.
     */
    private static final double SUBMERGED_TREBLE_DB = 12.0;

    private static double submergedTreble(Config cfg) {
        return Math.pow(10.0, -SUBMERGED_TREBLE_DB * Math.max(0f, cfg.submergedHearing) / 20.0);
    }

    /**
     * What fills this exact point: air, water or lava, or null inside a solid block (see
     * {@link MediaPath#step}). The surface of a fluid block counts, not just the block.
     */
    private static Medium mediumAt(Level level, AcousticDatabase db, BlockPos.MutableBlockPos pos, double x, double y, double z) {
        pos.set((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        FluidState fluid = level.getFluidState(pos);
        if (fluid.isEmpty()) {
            BlockState state = level.getBlockState(pos);
            return state.isAir() || state.getCollisionShape(level, pos).isEmpty() ? Medium.AIR : null;
        }
        if (y > pos.getY() + fluid.getHeight(level, pos)) return Medium.AIR; // above the surface, in the same block
        // A waterlogged block (a slab, stairs, a fence under water) is water only round the block
        // itself: the solid part of it is a solid, as on dry land.
        BlockState state = level.getBlockState(pos);
        if (!state.isAir()) {
            VoxelShape shape = state.getCollisionShape(level, pos);
            if (!shape.isEmpty()) {
                double lx = x - pos.getX(), ly = y - pos.getY(), lz = z - pos.getZ();
                for (net.minecraft.world.phys.AABB box : shape.toAabbs()) {
                    if (lx >= box.minX && lx <= box.maxX && ly >= box.minY && ly <= box.maxY && lz >= box.minZ && lz <= box.maxZ) return null;
                }
            }
        }
        return fluid.is(FluidTags.LAVA) ? db.lava() : db.water();
    }

    /** True for water or lava; false for air and for the inside of a solid block. */
    private static boolean isFluid(Medium medium) {
        return medium != null && medium != Medium.AIR;
    }

    /** Follows a path point to point, noting what it passes through every quarter block. */
    private static MediaPath media(Level level, AcousticDatabase db, double[]... points) {
        MediaPath path = new MediaPath();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 1; i < points.length; i++) {
            double[] a = points[i - 1], b = points[i];
            double dx = b[0] - a[0], dy = b[1] - a[1], dz = b[2] - a[2];
            double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (length < 1e-6) continue;
            int samples = Math.max(1, Math.min(MEDIA_MAX_SAMPLES, (int) Math.ceil(length / MEDIA_STEP)));
            path.heading(dx, dy, dz, Config.getInstance().waterSurfaceAngle);
            for (int k = 0; k < samples; k++) {
                double t = (k + 0.5) / samples;
                path.step(mediumAt(level, db, pos, a[0] + dx * t, a[1] + dy * t, a[2] + dz * t), length / samples);
            }
        }
        return path;
    }

    /** Gives one arrival its travel time through water and lava, and takes off what each surface crossing costs. */
    private static void applyMedia(Level level, AcousticDatabase db, Config cfg, Propagation.Arrival arrival, double[]... points) {
        MediaPath path = media(level, db, points);
        if (path.length() <= 0) return;
        arrival.seconds = path.seconds();
        arrival.airLength = path.airLength();
        double loss = path.crossingLossDb() * Math.max(0f, cfg.waterSurfaceStrength);
        if (loss <= 0) return;
        double kept = Bands.dbToEnergy(loss);
        for (int b = 0; b < Bands.COUNT; b++) arrival.energy[b] *= kept;
    }

    /** The speed of sound where the listener is, for the Doppler shift: about 343 in air (more in warm air, less in cold), about 1447 under water. */
    public static double speedOfSoundAt(Level level, Vec3 point) {
        AcousticDatabase db = database();
        if (db == null || !Config.getInstance().water) return wavefront.acoustics.Atmosphere.speed();
        Medium medium = mediumAt(level, db, new BlockPos.MutableBlockPos(), point.x, point.y, point.z);
        return medium == null || medium == Medium.AIR ? wavefront.acoustics.Atmosphere.speed() : medium.speed;
    }

    /**
     * How far above the spot where it lands a rain sound is heard from, in blocks.
     *
     * Rain is not a sound from one point. It is drops landing on everything around: the ground,
     * the grass, the top and the face of every step and ledge, the leaves. The game samples it at
     * about seven points a second, each standing for the rain over the area around it. Heard from
     * the very surface, a third of those points on uneven ground were hidden behind a one-block
     * step (worked out for a terraced hillside) and came out muffled, though the rain on the step
     * in front of them would not be. Rain then sounded patchy, and while walking it kept cutting
     * in and out as points went in and out of view. From a block up, an eighth are hidden: about
     * as many as are really behind something big enough to block the rain around them too.
     */
    private static final double RAIN_ABOVE = 1.0;

    /** How far above a lightning strike the thunder may be placed, in blocks, and in what steps it is tried. */
    private static final int THUNDER_HIGHEST = 96, THUNDER_STEP = 16;

    /**
     * Where a weather sound really leaves from, which is not where the game puts it.
     *
     * Rain: the game places each rain sound at the centre of the block the rain lands on, which
     * is inside the ground. From there nearly every rain sound has one to four blocks of earth
     * between it and the listener's ears (on flat ground, 416 of the 441 spots the game picks
     * from), so it was muffled or had to be bent round an edge that is not there. Rain is heard
     * from a block above where it lands (see RAIN_ABOVE). The one case left alone is the game's own
     * "rain overhead" sound, which it plays when the listener is under cover and the rain is
     * landing higher up; that sound already stands for rain heard through a roof.
     *
     * Thunder: the game places it where the lightning hits the ground, often more than a
     * hundred blocks off. A straight line to that spot runs along the ground, through every
     * hill and tree on the way, so thunder was muffled or silent. Thunder comes from the whole
     * length of the bolt, up into the sky. It is placed at the lowest point on the bolt that
     * the listener has a clear line to, or high up if there is none (indoors, underground).
     *
     * @param everywhere true for a sound the game plays to be heard from any distance, which among weather sounds is thunder
     */
    public static Vec3 weatherLeavesFrom(Level level, net.minecraft.world.entity.Entity player, Vec3 listener, Vec3 source, boolean everywhere) {
        try {
            if (everywhere) {
                for (int up = 0; up <= THUNDER_HIGHEST; up += THUNDER_STEP) {
                    Vec3 at = new Vec3(source.x, source.y + Math.max(up, 1.5), source.z);
                    BlockHitResult hit = level.clip(new ClipContext(listener, at, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
                    if (hit.getType() == HitResult.Type.MISS) return at;
                }
                return new Vec3(source.x, source.y + THUNDER_HIGHEST, source.z);
            }
            BlockPos cell = BlockPos.containing(source);
            BlockState state = level.getBlockState(cell);
            VoxelShape shape = state.getCollisionShape(level, cell);
            boolean water = !state.getFluidState().isEmpty();
            if (shape.isEmpty() && !water) return source; // already in the open
            BlockPos above = cell.above();
            BlockState over = level.getBlockState(above);
            if (!over.getFluidState().isEmpty() || !over.getCollisionShape(level, above).isEmpty()) return source; // nothing open above it
            // The game's own test for "the rain is overhead and the listener is under cover".
            int ears = (int) Math.floor(listener.y);
            BlockPos listenerCell = BlockPos.containing(listener);
            if (cell.getY() > ears + 1
                    && level.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, listenerCell).getY() > ears) {
                return source;
            }
            double top = cell.getY() + (shape.isEmpty() ? 1.0 : shape.max(Direction.Axis.Y));
            return new Vec3(source.x, top + RAIN_ABOVE, source.z);
        } catch (Throwable t) {
            return source; // a part of the world that is not loaded: the sound stays where the game put it
        }
    }

    /**
     * The block a sound starts inside, which must not count as a wall in front of it: a piston,
     * a door or a note block sounds from the centre of its own block.
     *
     * A double chest sounds from the middle of the pair, which is exactly on the face between
     * its two halves. Going by position alone the sound would belong to one half, and the other
     * half would muffle it for anyone standing on that side. So when a sound sits on the face
     * between two blocks of the same kind, both are its own.
     */
    private static final class OwnBlock {
        /** How close to a face (in blocks) counts as on it. */
        private static final double ON_FACE = 0.01;

        private final int x, y, z;
        /** Up to three neighbours of the same kind, as x, y, z one after another. */
        private final int[] others;

        private OwnBlock(int x, int y, int z, int[] others) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.others = others;
        }

        static OwnBlock of(Level level, Vec3 source) {
            BlockPos cell = BlockPos.containing(source);
            int[] others = new int[0];
            try {
                Block own = level.getBlockState(cell).getBlock();
                double[] within = {source.x - cell.getX(), source.y - cell.getY(), source.z - cell.getZ()};
                for (int axis = 0; axis < 3; axis++) {
                    int step = within[axis] < ON_FACE ? -1 : within[axis] > 1 - ON_FACE ? 1 : 0;
                    if (step == 0) continue;
                    BlockPos other = cell.offset(axis == 0 ? step : 0, axis == 1 ? step : 0, axis == 2 ? step : 0);
                    BlockState there = level.getBlockState(other);
                    if (there.isAir() || there.getBlock() != own) continue;
                    others = java.util.Arrays.copyOf(others, others.length + 3);
                    others[others.length - 3] = other.getX();
                    others[others.length - 2] = other.getY();
                    others[others.length - 1] = other.getZ();
                }
            } catch (Throwable ignored) {
                // a part of the world that is not loaded: the sound keeps just its one block
            }
            return new OwnBlock(cell.getX(), cell.getY(), cell.getZ(), others);
        }

        boolean is(int px, int py, int pz) {
            if (px == x && py == y && pz == z) return true;
            for (int i = 0; i < others.length; i += 3) {
                if (px == others[i] && py == others[i + 1] && pz == others[i + 2]) return true;
            }
            return false;
        }
    }

    /** Adds up what every block on the straight line between listener and source does to the sound. */
    private static Occlusion traceDirect(Level level, AcousticDatabase db, Vec3 listener, Vec3 source, OwnBlock sourceCell, boolean[] touchedFluid) {
        Occlusion occlusion = new Occlusion();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int maxCells = (int) (listener.distanceTo(source) * 3) + 8;

        VoxelLine.walk(listener.x, listener.y, listener.z, source.x, source.y, source.z, maxCells, (x, y, z) -> {
            // Block sounds (pistons, doors, note blocks) start at the centre of their own block.
            if (sourceCell.is(x, y, z)) return true;
            pos.set(x, y, z);
            BlockState state = level.getBlockState(pos);
            if (state.isAir()) return true;
            if (!touchedFluid[0] && !state.getFluidState().isEmpty()) touchedFluid[0] = true;
            BlockInfo info = info(db, state);
            if (info.ignored()) return true;
            VoxelShape shape = state.getCollisionShape(level, pos);
            if (shape.isEmpty()) return true; // open fence gates, plants, fluids
            if (info.partlyOpen()) {
                occlusion.throughPartlyOpen(info.material, info.fill);
                return true;
            }
            List<AABB> parts = shape.toAabbs();
            double[][] boxes = new double[parts.size()][];
            for (int i = 0; i < boxes.length; i++) {
                AABB a = parts.get(i);
                boxes[i] = new double[]{x + a.minX, y + a.minY, z + a.minZ, x + a.maxX, y + a.maxY, z + a.maxZ};
            }
            double thickness = Occlusion.lengthInsideBoxes(listener.x, listener.y, listener.z,
                    source.x, source.y, source.z, boxes);
            occlusion.throughSolid(info.material, thickness);
            return true;
        });
        return occlusion;
    }

    // ------------------------------------------------------------------ distinct echoes

    /** One echo to play: where it seems to come from, its filter settings and how far it travelled. */
    public static final class EchoResult {
        /** Where the echo's sound is placed: a short way from the listener, towards the bounce point. */
        public final Vec3 position;
        /** The point on the surface the sound bounces off. */
        public final Vec3 bounce;
        public final float gain, gainLF, gainHF, pathLength;
        /** How long the echo takes to arrive, in seconds. */
        public final float seconds;
        /** Which of the six block directions the surface lies in (0..5). */
        public final int direction;

        EchoResult(int direction, Vec3 bounce, Vec3 position, float gain, float gainLF, float gainHF, float pathLength, float seconds) {
            this.seconds = seconds;
            this.direction = direction;
            this.bounce = bounce;
            this.position = position;
            this.gain = gain;
            this.gainLF = gainLF;
            this.gainHF = gainHF;
            this.pathLength = pathLength;
        }
    }

    private static final Direction[] ECHO_DIRECTIONS = Direction.values();
    /**
     * How far from the listener an echo's sound is placed; its loudness is set by its filter
     * instead. Far enough that a step by the listener between two updates barely changes the
     * direction it is heard from, near enough to stay well inside every sound's hearing range.
     */
    private static final double ECHO_PLACEMENT = 4.0;
    /** With rough echoes on, how many blocks either side of the plane a surface may lie. */
    private static final int ROUGH_DEPTH = 2;

    /**
     * Looks for large surfaces that bounce this sound back to the listener late enough to be
     * heard as a separate echo. Returns the strongest few, loudest first. Surfaces must be flat
     * unless rough echoes are switched on.
     *
     * @param loudness how loud the sound itself is at the listener before any walls (0..1)
     */
    public static List<EchoResult> echoes(Level level, net.minecraft.world.entity.Entity player, Vec3 listener, Vec3 source, float loudness) {
        List<EchoResult> found = new java.util.ArrayList<>();
        Config cfg = Config.getInstance();
        AcousticDatabase db = database();
        if (db == null || !cfg.echoes || loudness <= 0.01f || wavefront.acoustics.Atmosphere.vacuum()) return found;

        double[] lis = {listener.x, listener.y, listener.z};
        double[] src = {source.x, source.y, source.z};
        double straight = listener.distanceTo(source);
        Vec3 middle = new Vec3((listener.x + source.x) / 2, (listener.y + source.y) / 2, (listener.z + source.z) / 2);
        WorldView view = new WorldView(level, player, db, OwnBlock.of(level, source));
        int range = cfg.echoRange;
        // Under water the echo is timed and weakened by what its path passes through.
        Medium listenerIn = cfg.water ? mediumAt(level, db, new BlockPos.MutableBlockPos(), listener.x, listener.y, listener.z) : Medium.AIR;
        boolean wet = cfg.water && (isFluid(listenerIn)
                || isFluid(mediumAt(level, db, new BlockPos.MutableBlockPos(), source.x, source.y, source.z)));
        double straightSeconds = wet ? media(level, db, src, lis).seconds() : straight / wavefront.acoustics.Atmosphere.speed();

        for (Direction direction : ECHO_DIRECTIONS) {
            int axis = direction.getAxis().ordinal();
            int sign = direction.getAxisDirection().getStep();
            // Find the nearest surface straight out from between the source and the listener.
            Vec3 end = new Vec3(middle.x + direction.getStepX() * range, middle.y + direction.getStepY() * range,
                    middle.z + direction.getStepZ() * range);
            // Below a listener in the air, the surface of water or lava counts as well: sound in air
            // cannot get into a liquid and nearly all of it bounces back, so a still pond or lake
            // is as good a mirror as stone (which is why voices carry over water).
            boolean liquids = direction == Direction.DOWN && !wet;
            BlockHitResult hit = level.clip(new ClipContext(middle, end, ClipContext.Block.COLLIDER,
                    liquids ? ClipContext.Fluid.ANY : ClipContext.Fluid.NONE, player));
            if (hit.getType() != HitResult.Type.BLOCK) continue;
            FluidState liquid = liquids ? level.getFluidState(hit.getBlockPos()) : null;
            boolean liquidSurface = liquid != null && !liquid.isEmpty();
            Vec3 at = hit.getLocation();
            double plane = axis == 0 ? at.x : axis == 1 ? at.y : at.z;

            Echo.Reflection reflection = Echo.reflect(src, lis, axis, plane);
            if (reflection == null || !reflection.distinct() || reflection.pathLength > range * 2.0) continue;

            // Look at the 5 by 5 patch of surface round the bounce point. Normally every column must
            // have its face exactly on the plane; with rough echoes on, a face may lie up to
            // ROUGH_DEPTH blocks either side of it.
            double[] p = reflection.point;
            int[] cell = {(int) Math.floor(p[0]), (int) Math.floor(p[1]), (int) Math.floor(p[2])};
            int behind = (int) Math.floor(plane + sign * 0.5);
            int u = (axis + 1) % 3, v = (axis + 2) % 3;
            int reach = cfg.echoRough ? ROUGH_DEPTH : 0;
            int[] depths = new int[25];
            for (int du = -2; du <= 2; du++) {
                for (int dv = -2; dv <= 2; dv++) {
                    depths[(du + 2) * 5 + dv + 2] = liquidSurface
                            ? liquidTop(level, view, cell, u, v, du, dv, behind)
                            : surfaceDepth(view, cell, axis, u, v, du, dv, behind, sign, reach);
                }
            }
            Echo.Patch patch = Echo.patch(depths);
            double facePlane = plane; // where the bounce point sits: in front of whatever sticks out furthest
            if (cfg.echoRough) {
                if (patch.coverage < Echo.MIN_ROUGH_COVERAGE) continue;
                facePlane = plane + sign * patch.nearest;
                if (patch.meanDepth != 0) {
                    // Bounce off the average depth of the patch, not off the one block the search happened to hit.
                    reflection = Echo.reflect(src, lis, axis, plane + sign * patch.meanDepth);
                    if (reflection == null || !reflection.distinct() || reflection.pathLength > range * 2.0) continue;
                    p = reflection.point;
                }
            } else if (patch.count < 15) {
                continue; // a broad flat face needs at least 15 of the 25 blocks
            }

            // Both legs of the bounce must be clear. Step a little off the surface so it does not block itself.
            double[] off = p.clone();
            off[axis] = facePlane - sign * 0.05;
            if (!view.segmentClear(src[0], src[1], src[2], off[0], off[1], off[2])) continue;
            if (!view.segmentClear(off[0], off[1], off[2], lis[0], lis[1], lis[2])) continue;

            // The material of the surface: the block at the middle of the patch, or the first one found.
            int column = depths[12] != Echo.NO_SURFACE ? 12 : -1;
            for (int i = 0; i < depths.length && column < 0; i++) {
                if (depths[i] != Echo.NO_SURFACE) column = i;
            }
            int[] surface = cell.clone();
            surface[u] += column / 5 - 2;
            surface[v] += column % 5 - 2;
            surface[axis] = behind + sign * depths[column];
            AcousticMaterial material = liquidSurface
                    ? db.material(liquid.is(FluidTags.LAVA) ? "lava" : "water")
                    : Weathering.surface(db, level, new BlockPos(surface[0], surface[1], surface[2]), direction.getOpposite());
            if (material == null) continue;
            double seconds = reflection.pathLength / wavefront.acoustics.Atmosphere.speed(), airShare = 1.0, crossingLoss = 0.0;
            if (wet) {
                MediaPath path = media(level, db, src, off, lis);
                seconds = path.seconds();
                // Sound is so fast in water that a bounce has to go much further to arrive late enough to be an echo.
                if (seconds - straightSeconds < 0.05) continue;
                airShare = path.airLength() / Math.max(1e-6, path.length());
                crossingLoss = path.crossingLossDb() * Math.max(0f, cfg.waterSurfaceStrength);
            }
            double[] energy = Echo.bounceEnergy(reflection, Echo.notReflected(material.absorption, material.realLoss1m), cfg.airAbsorptionStrength * airShare);
            for (int b = 0; b < Bands.COUNT; b++) {
                if (cfg.echoRough) energy[b] *= Echo.surfaceReturn(b, patch, reflection.cosIncidence);
                if (crossingLoss > 0) energy[b] *= Bands.dbToEnergy(crossingLoss);
            }
            Propagation.Result r = Propagation.combine(lis, src, List.of(new Propagation.Arrival(energy, reflection.pathLength, off)));
            double echoGainHF = isFluid(listenerIn) ? r.gainHF * submergedTreble(cfg) : r.gainHF;

            double amplitude = r.gain * Echo.spreading(straight, reflection.pathLength) * loudness * cfg.echoStrength;
            if (amplitude < 0.01) continue; // more than 40 dB down: not worth a sound channel
            Vec3 bounce = new Vec3(off[0], off[1], off[2]);
            found.add(new EchoResult(direction.ordinal(), bounce, echoPlacementFor(listener, bounce),
                    (float) Math.min(1.0, amplitude), (float) r.gainLF, (float) echoGainHF, (float) reflection.pathLength, (float) seconds));
        }
        found.sort((a, b) -> Float.compare(b.gain, a.gain));
        while (found.size() > cfg.echoCount) found.remove(found.size() - 1);
        return found;
    }

    /**
     * How deep one column of a surface patch lies: 0 if its face is on the plane, positive if it
     * is set back, negative if it sticks out, {@link Echo#NO_SURFACE} if there is no face within
     * {@code reach} blocks. A face is a solid block with an open block in front of it.
     */
    /**
     * For a liquid surface below the listener: 0 if this column of the patch is the top of a
     * liquid with open air above it, {@link Echo#NO_SURFACE} otherwise.
     */
    private static int liquidTop(Level level, WorldView view, int[] cell, int u, int v, int du, int dv, int y) {
        int[] c = cell.clone();
        c[u] += du;
        c[v] += dv;
        BlockPos at = new BlockPos(c[0], y, c[2]);
        if (level.getFluidState(at).isEmpty() || !level.getFluidState(at.above()).isEmpty()) return Echo.NO_SURFACE;
        return view.isOpen(c[0], y + 1, c[2]) ? 0 : Echo.NO_SURFACE;
    }

    private static int surfaceDepth(WorldView view, int[] cell, int axis, int u, int v, int du, int dv, int behind, int sign, int reach) {
        int[] c = cell.clone();
        c[u] += du;
        c[v] += dv;
        for (int k = -reach; k <= reach; k++) {
            c[axis] = behind + sign * k;
            if (view.isOpen(c[0], c[1], c[2])) continue;
            c[axis] = behind + sign * (k - 1);
            if (view.isOpen(c[0], c[1], c[2])) return k;
        }
        return Echo.NO_SURFACE;
    }

    /** The distance from the listener at which echo sounds are placed. */
    public static double echoPlacement() {
        return ECHO_PLACEMENT;
    }

    /** Where to put an echo's sound for a listener here: a short way off, straight towards the bounce point. */
    public static Vec3 echoPlacementFor(Vec3 listener, Vec3 bounce) {
        double dx = bounce.x - listener.x, dy = bounce.y - listener.y, dz = bounce.z - listener.z;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-6) return listener;
        double scale = ECHO_PLACEMENT / len;
        return new Vec3(listener.x + dx * scale, listener.y + dy * scale, listener.z + dz * scale);
    }

    // ------------------------------------------------------------------ world view for path finding

    /** Lets the path finder look at the Minecraft world. One instance per solve; it caches what it reads. */
    private static final class WorldView implements PathFinder.World, StructureBorne.World {
        private static final byte OPEN_EMPTY = 0, OPEN_PARTIAL = 1, CLOSED = 2;

        private final Level level;
        private final net.minecraft.world.entity.Entity player;
        private final AcousticDatabase db;
        private final OwnBlock sourceCell;
        private final wavefront.acoustics.LongMaps.ToByte cells = new wavefront.acoustics.LongMaps.ToByte(512);
        private final BlockPos.MutableBlockPos scratch = new BlockPos.MutableBlockPos();

        WorldView(Level level, net.minecraft.world.entity.Entity player, AcousticDatabase db, OwnBlock sourceCell) {
            this.level = level;
            this.player = player;
            this.db = db;
            this.sourceCell = sourceCell;
        }

        private byte classify(int x, int y, int z) {
            long key = BlockPos.asLong(x, y, z);
            int known = cells.get(key);
            if (known >= 0) return (byte) known;
            scratch.set(x, y, z);
            BlockState state = level.getBlockState(scratch);
            byte result;
            if (state.isAir()) {
                result = OPEN_EMPTY;
            } else if (passesSound(state)) {
                result = OPEN_EMPTY;
            } else {
                VoxelShape shape = state.getCollisionShape(level, scratch);
                if (shape.isEmpty()) result = OPEN_EMPTY;
                else if (Block.isShapeFullBlock(shape)) result = CLOSED;
                else result = OPEN_PARTIAL; // doors, slabs, stairs, trapdoors: needs an exact check
            }
            cells.put(key, result);
            return result;
        }

        /** For sound through the blocks: what this cell is made of, if it is solid enough to carry shaking. */
        @Override
        public AcousticMaterial solidAt(int x, int y, int z) {
            scratch.set(x, y, z);
            BlockState state = level.getBlockState(scratch);
            if (state.isAir()) return null; // (water itself has no shape, so it is left out below; a waterlogged block is still solid)
            BlockInfo info = info(db, state);
            if (info.ignored() || state.getCollisionShape(level, scratch).isEmpty()) return null;
            return info.material;
        }

        /** Blocks sound walks straight through when looking for a route: ignored and mostly-open ones. */
        private boolean passesSound(BlockState state) {
            BlockInfo info = info(db, state);
            return info.ignored() || (info.partlyOpen() && info.fill <= 0.5);
        }

        @Override
        public boolean isOpen(int x, int y, int z) {
            return classify(x, y, z) != CLOSED;
        }

        @Override
        public boolean isEmpty(int x, int y, int z) {
            return classify(x, y, z) == OPEN_EMPTY;
        }

        @Override
        public boolean segmentClear(double ax, double ay, double az, double bx, double by, double bz) {
            Vec3 from = new Vec3(ax, ay, az), to = new Vec3(bx, by, bz);
            ClipContext context = new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player) {
                @Override
                public VoxelShape getBlockShape(BlockState blockState, BlockGetter world, BlockPos pos) {
                    // The sound's own block and anything sound passes through must not stop the line.
                    if (sourceCell.is(pos.getX(), pos.getY(), pos.getZ()) || passesSound(blockState)) return Shapes.empty();
                    return super.getBlockShape(blockState, world, pos);
                }
            };
            BlockHitResult hit = level.clip(context);
            return hit.getType() != HitResult.Type.BLOCK;
        }
    }
}
