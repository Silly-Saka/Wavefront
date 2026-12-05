package wavefront.listen;

import com.redsmods.wavefront.RaycastingHelper;
import com.redsmods.wavefront.config.Config;
import com.redsmods.wavefront.wrappers.RedPermeatedSoundInstance;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import wavefront.mc.SoundClock;

import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A listening test, run by the "Listening test" workflow on GitHub, never shipped in the mod.
 *
 * It makes a world, makes it rain, and then stands, walks and sprints the player about, first
 * with the rain and thunder left to vanilla Minecraft and then with Wavefront working on them.
 * The audio library is told to write everything the game plays into a sound file instead of
 * to speakers, so the recording is exactly what a player would hear. Each part's start is
 * written down on the audio device's own clock, which is also the position in that file.
 *
 * With WAVEFRONT_LISTEN_TERRAIN=terraces the flat test world is first given low terraces with
 * grass on them, like a hillside meadow, and the player runs up and down across them.
 *
 * Every tick it also looks at what Wavefront is doing to each rain sound still playing: how
 * loud, how dulled, where it is placed, and how much each of those jumped since the last tick.
 */
public class RainListenTest implements FabricClientGameTest {
    private static String env(String name, String otherwise) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? otherwise : value;
    }

    /** How long each part lasts, in seconds of sound. */
    private static final double PART_SECONDS = Double.parseDouble(env("WAVEFRONT_LISTEN_SECONDS", "10"));

    private int strikes = 0;
    private long lastTaken = -1, lastPassed = -1, lastSkipped = -1, lastFlat = -1;
    private final java.util.Set<RedPermeatedSoundInstance> notesSeen = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    /** When each game tick happened, on the sound clock: changes to playing sounds are made once a tick. */
    private PrintWriter tickTimes;
    private PrintWriter markers;
    private String part = "start";
    private final Map<RedPermeatedSoundInstance, double[]> last = new HashMap<>();
    private final Map<String, Stats> stats = new LinkedHashMap<>();
    private static Field gainField, gainHFField, bassField;

    /** What was seen of Wavefront's rain sounds during one part. */
    private static final class Stats {
        int ticks, soundTicks, changes, over1, over3, over6, turns, dulled, heavilyDulled, started;
        double sumAbsDb, roundSum, roundMost;
        int rounds;
        double holdSum;
        /** Sounds taken in by the mod; played by the mod (weather, other); played as vanilla (weather, other). */
        long taken, modWeather, modOther, plainWeather, plainOther, passed, skipped;
        double modOtherVolume, plainOtherVolume;
        /** Sounds playing at once, summed over ticks, and the most; echo and blast copies among them. */
        long voiceSum, voiceMost, echoVoiceSum, extrasLeftOut, flatRain;
        /** What was playing at the tick with the most sounds playing at once. */
        Map<String, Integer> busiest = Map.of();
        final List<long[]> noteStarts = new ArrayList<>();
        double lastRound = -1;
        /** When each new rain sound is set to start, on the sound clock. */
        final List<Long> starts = new ArrayList<>();
        /** For each new rain sound: how loud Wavefront makes it, and how loud vanilla would have. */
        final List<double[]> loudness = new ArrayList<>();
        int echoCopies, rainSounds;
        double bassSum;
        long firstNanos, lastNanos, firstWall, lastWall;
    }

    @Override
    public void runTest(ClientGameTestContext context) {
        Path out = Path.of(env("WAVEFRONT_LISTEN_OUT", "listen-out")).toAbsolutePath();
        try {
            Files.createDirectories(out);
            markers = new PrintWriter(Files.newBufferedWriter(out.resolve("markers.txt")), true);
            tickTimes = new PrintWriter(Files.newBufferedWriter(out.resolve("ticks.txt")), true);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        try {
            gainField = RedPermeatedSoundInstance.class.getDeclaredField("gain");
            gainField.setAccessible(true);
            gainHFField = RedPermeatedSoundInstance.class.getDeclaredField("gainHF");
            gainHFField.setAccessible(true);
            bassField = RedPermeatedSoundInstance.class.getDeclaredField("bassSend");
            bassField.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            gainField = null;
            gainHFField = null;
        }

        context.runOnClient(client -> client.getSoundManager().addListener((sound, set, range) -> {
            Stats st = stats.computeIfAbsent(part, k -> new Stats());
            boolean weather = sound.getSource() == SoundSource.WEATHER;
            if (sound instanceof RedPermeatedSoundInstance r) {
                if (r.isFixedEcho()) return;
                if (weather) st.modWeather++;
                else {
                    st.modOther++;
                    st.modOtherVolume += sound.getVolume();
                }
            } else {
                if (weather) st.plainWeather++;
                else {
                    st.plainOther++;
                    st.plainOtherVolume += sound.getVolume();
                }
            }
        }));
        context.runOnClient(client -> {
            // Full volume for the weather; everything else silent unless asked for, so that the
            // recording is rain and thunder alone (footsteps, animals and the like would hide it).
            boolean everything = "0".equals(env("WAVEFRONT_LISTEN_WEATHER_ONLY", "1"));
            for (SoundSource source : SoundSource.values()) {
                // (Note blocks play as records.)
                boolean keep = everything || source == SoundSource.MASTER || source == SoundSource.WEATHER || source == SoundSource.RECORDS;
                client.options.getSoundSourceOptionInstance(source).set(keep ? 1.0 : 0.0);
            }
            client.options.renderDistance().set(4);
            wavefront.mc.Voices.keepNames = true; // what is playing, by name (voices.tsv)
            // Steps up one block are taken by jumping, as a player walking about would.
            client.options.autoJump().set(true);
            // Directional Audio (the audio library's headphone mode), if asked for.
            if ("1".equals(env("WAVEFRONT_LISTEN_HRTF", ""))) {
                client.options.directionalAudio().set(true);
                client.getSoundManager().reload();
            }
            // Automatic Quality would rebuild the settings now and then, undoing the test's changes.
            Config.setAutoLevel(0);
            Config.chosen().autoQuality = false;
        });

        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            TestServerContext server = world.getServer();
            context.waitTicks(40);
            if ("terraces".equals(env("WAVEFRONT_LISTEN_TERRAIN", "flat"))) {
                terraces(context, server);
            }
            server.runCommand("weather rain 1000000");
            server.runCommand("time set noon");
            int mobs = Integer.parseInt(env("WAVEFRONT_LISTEN_MOBS", "0"));
            if (mobs > 0) mobs(context, server, mobs);
            // Let the rain get going.
            context.waitTicks(100);

            String only = env("WAVEFRONT_LISTEN_ONLY", "");
            if ("turn".equals(env("WAVEFRONT_LISTEN_SET", ""))) {
                turnSet(context, server);
                only = "none";
            }
            if (!"wavefront".equals(only) && !"none".equals(only)) {
                setVanilla(context, true);
                runParts(context, server, "vanilla");
            }
            if (!"vanilla".equals(only) && !"none".equals(only)) {
                setVanilla(context, false);
                if ("limit".equals(env("WAVEFRONT_LISTEN_WAVEFRONT", "both"))) {
                    // With no limit on the sounds playing at once, and rain given echo copies as before.
                    context.runOnClient(client -> wavefront.mc.Voices.enabled = false);
                    runParts(context, server, "wavefront-unlimited");
                    context.runOnClient(client -> wavefront.mc.Voices.enabled = true);
                } else if (!"new".equals(env("WAVEFRONT_LISTEN_WAVEFRONT", "both"))) {
                    // The mod as it was: each round's sounds started together when the round finished.
                    setRhythm(context, false);
                    runParts(context, server, "wavefront-old");
                }
                setRhythm(context, true);
                runParts(context, server, "wavefront");
                if ("1".equals(env("WAVEFRONT_LISTEN_ISOLATE", ""))) isolate(context, server);
            }
            mark(context, "-end");
        } finally {
            markers.close();
            tickTimes.close();
            writeStats(out.resolve("sounds.tsv"));
        }
    }

    /**
     * Low terraces with grass on them, along the line the player runs on: strips three blocks
     * deep, rising and falling a block at a time, with a few trees beside the line.
     */
    /**
     * Hostile mobs standing about on both sides of the walking line, as on a player's hillside in
     * the rain at night. They are kept from moving or attacking; they still make their sounds.
     */
    private void mobs(ClientGameTestContext context, TestServerContext server, int count) {
        Vec3 p = context.computeOnClient(client -> client.player.position());
        server.runCommand("difficulty normal");
        server.runCommand("gamerule doMobSpawning false");
        String[] kinds = {"zombie", "skeleton", "spider", "creeper", "zombie", "skeleton"};
        java.util.Random random = new java.util.Random(7);
        for (int i = 0; i < count; i++) {
            double side = (i % 2 == 0 ? 1 : -1) * (4 + random.nextInt(12));
            double along = -40 + random.nextInt(81);
            server.runCommand(String.format(Locale.ROOT, "summon minecraft:%s %.1f %.1f %.1f {NoAI:1b,PersistenceRequired:1b}",
                    kinds[i % kinds.length], p.x + side, p.y + 3, p.z + along));
        }
        context.waitTicks(20);
    }

    private void terraces(ClientGameTestContext context, TestServerContext server) {
        Vec3 p = context.computeOnClient(client -> client.player.position());
        int px = (int) Math.floor(p.x), pz = (int) Math.floor(p.z), sy = (int) Math.floor(p.y);
        int[] heights = {0, 1, 2, 1};
        for (int i = 0; i < 40; i++) {
            int z0 = pz - 60 + i * 3;
            int h = Math.abs(z0 - pz) < 4 ? 0 : heights[i % 4];
            if (h > 0) {
                server.runCommand(String.format(Locale.ROOT, "fill %d %d %d %d %d %d minecraft:grass_block", px - 30, sy, z0, px + 30, sy + h - 1, z0 + 2));
            }
            server.runCommand(String.format(Locale.ROOT, "fill %d %d %d %d %d %d minecraft:short_grass replace minecraft:air", px - 30, sy + h, z0, px + 30, sy + h, z0 + 2));
        }
        // Clear the grass off the line itself, so walking is not slowed, and plant some trees beside it.
        server.runCommand(String.format(Locale.ROOT, "fill %d %d %d %d %d %d minecraft:air replace minecraft:short_grass", px - 1, sy, pz - 60, px + 1, sy + 3, pz + 60));
        for (int dz = -50; dz <= 50; dz += 17) {
            server.runCommand(String.format(Locale.ROOT, "place feature minecraft:oak %d %d %d", px + 7, sy + 3, pz + dz));
            server.runCommand(String.format(Locale.ROOT, "place feature minecraft:oak %d %d %d", px - 9, sy + 3, pz + dz + 8));
        }
        server.runCommand(String.format(Locale.ROOT, "tp @a %d %d %d", px, sy, pz));
        context.waitTicks(40);
    }

    /** One feature switched off at a time, standing and sprinting, to see which one makes a difference. */
    private void isolate(ClientGameTestContext context, TestServerContext server) {
        // Each feature is tried standing still with lightning, which is where the crackling was
        // reported. (Standing, so the player stays on the test ground.)
        String[][] features = {{"blastWave"}, {"fullBass"}, {"waveBass"}, {"reverb"}, {"echoes"}};
        for (String[] off : features) {
            set(context, off, false);
            String name = "wavefront-no-" + String.join("-", off);
            run(context, server, name + "-settle", 1.5, 0f, false, false, false);
            run(context, server, name + "-still-notes", PART_SECONDS, 0f, false, false, false, true);
            set(context, off, true);
        }
    }

    /**
     * Turning on the spot and lightning right beside the player, each with vanilla, with the mod,
     * and with the mod without source sizes and without keeping each sound's timing.
     */
    private void turnSet(ClientGameTestContext context, TestServerContext server) {
        setVanilla(context, true);
        turnParts(context, server, "vanilla");
        setVanilla(context, false);
        turnParts(context, server, "wavefront");
        context.runOnClient(client -> wavefront.mc.SourceSize.enabled = false);
        turnParts(context, server, "nosize");
        context.runOnClient(client -> wavefront.mc.SourceSize.enabled = true);
        // Lightning right beside the player with one feature off at a time: which one makes it louder than vanilla.
        String[][] features = {{"blastWave"}, {"fullBass"}, {"echoes"}, {"reverb"}};
        for (String[] off : features) {
            set(context, off, false);
            String name = "no-" + String.join("-", off);
            spin(context, server, name + "-settle", 2.0, 0, false, false);
            spin(context, server, name + "-thunder-close", PART_SECONDS, 0, true, false);
            set(context, off, true);
        }
    }

    private void turnParts(ClientGameTestContext context, TestServerContext server, String who) {
        spin(context, server, who + "-settle", 2.0, 0, false, false);
        spin(context, server, who + "-still", PART_SECONDS, 0, false, true);
        spin(context, server, who + "-turn", PART_SECONDS, 6, false, true);
        spin(context, server, who + "-thunder-close", PART_SECONDS, 0, true, false);
    }

    /** Standing on the spot, turning by this many degrees a tick, with a note block and/or lightning 4 blocks away. */
    private void spin(ClientGameTestContext context, TestServerContext server, String name, double seconds,
                      float degreesPerTick, boolean lightning, boolean notes) {
        mark(context, name);
        long start = deviceNanos(context);
        double nextStrike = 1.0, nextNote = 0.3;
        float yaw = 0f;
        int note = 0;
        while (deviceNanos(context) - start < seconds * 1e9) {
            double at = (deviceNanos(context) - start) / 1e9;
            Vec3 p = context.computeOnClient(client -> client.player.position());
            if (lightning && at >= nextStrike) {
                server.runCommand(String.format(Locale.ROOT, "summon minecraft:lightning_bolt %.1f %.1f %.1f", p.x + 4, p.y, p.z));
                nextStrike += 4.0;
            }
            if (notes && at >= nextNote) {
                float pitch = new float[]{0.5f, 0.6f, 0.7f, 0.5f}[note++ % 4];
                server.runCommand(String.format(Locale.ROOT, "playsound minecraft:block.note_block.bass record @a %.1f %.1f %.1f 3 %.2f", p.x + 3, p.y + 0.5, p.z, pitch));
                nextNote += 0.4;
            }
            if (degreesPerTick != 0) {
                yaw += degreesPerTick;
                context.getInput().lookAt(yaw, 0f);
            }
            context.waitTick();
            context.runOnClient(this::look);
        }
    }

    private void set(ClientGameTestContext context, String[] fields, boolean value) {
        context.runOnClient(client -> {
            for (String f : fields) {
                try {
                    Config.class.getField(f).setBoolean(Config.getInstance(), value);
                } catch (ReflectiveOperationException e) {
                    throw new RuntimeException(e);
                }
            }
        });
    }

    private void setRhythm(ClientGameTestContext context, boolean on) {
        context.runOnClient(client -> wavefront.mc.SoundRhythm.enabled = on);
    }

    /** Rain and thunder left to vanilla Minecraft (true), or worked on by Wavefront (false). */
    private void setVanilla(ClientGameTestContext context, boolean vanilla) {
        context.runOnClient(client -> {
            List<String> list = new ArrayList<>(Config.getInstance().soundBlacklist == null ? List.of() : Config.getInstance().soundBlacklist);
            list.removeIf(s -> s.equals("weather.rain") || s.equals("lightning_bolt") || s.equals("note_block"));
            if (vanilla) {
                list.add("weather.rain");
                list.add("lightning_bolt");
                list.add("note_block");
            }
            Config.getInstance().soundBlacklist = list;
        });
    }

    private void runParts(ClientGameTestContext context, TestServerContext server, String who) {
        // Settle: a second or two for sounds from the last part to die away.
        run(context, server, who + "-settle", 2.0, 0f, false, false, false);
        run(context, server, who + "-still", PART_SECONDS, 0f, false, false, false);
        run(context, server, who + "-walk", PART_SECONDS, 0f, true, false, false);
        run(context, server, who + "-sprint", PART_SECONDS, 180f, true, true, false);
        // Sprinting, with lightning striking 30 blocks to the side now and then.
        run(context, server, who + "-sprint-thunder", PART_SECONDS, 0f, true, true, true);
        run(context, server, who + "-still-thunder", PART_SECONDS, 0f, false, false, true);
        // A bass note block playing beside the player, standing and then walking past.
        run(context, server, who + "-notes-settle", 2.0, 0f, false, false, false);
        run(context, server, who + "-still-notes", PART_SECONDS, 0f, false, false, false, true);
        run(context, server, who + "-walk-notes", PART_SECONDS, 180f, true, false, false, true);
    }

    private void run(ClientGameTestContext context, TestServerContext server, String name, double seconds,
                     float yaw, boolean walk, boolean sprint, boolean lightning) {
        run(context, server, name, seconds, yaw, walk, sprint, lightning, false);
    }

    private void run(ClientGameTestContext context, TestServerContext server, String name, double seconds,
                     float yaw, boolean walk, boolean sprint, boolean lightning, boolean notes) {
        context.getInput().lookAt(yaw, 0f);
        if (walk) context.getInput().holdKey(o -> o.keyUp);
        if (sprint) context.getInput().holdKey(o -> o.keySprint);
        mark(context, name);
        long start = deviceNanos(context);
        double nextStrike = 1.0, nextNote = 0.3;
        int note = 0;
        while (deviceNanos(context) - start < seconds * 1e9) {
            if (notes && (deviceNanos(context) - start) / 1e9 >= nextNote) {
                // A note block's bass, three blocks to the side, played the way a note block plays it.
                Vec3 at = context.computeOnClient(client -> client.player.position());
                float pitch = new float[]{0.5f, 0.6f, 0.7f, 0.5f}[note++ % 4];
                server.runCommand(String.format(Locale.ROOT, "playsound minecraft:block.note_block.bass record @a %.1f %.1f %.1f 3 %.2f", at.x + 3, at.y + 0.5, at.z, pitch));
                nextNote += 0.4;
            }
            if (lightning && (deviceNanos(context) - start) / 1e9 >= nextStrike) {
                Vec3 at = context.computeOnClient(client -> client.player.position());
                // Alternately 30 blocks off and close by (8 blocks): close thunder is the loudest sound there is.
                double off = (strikes++ % 2 == 0) ? 30 : 8;
                server.runCommand(String.format(Locale.ROOT, "summon minecraft:lightning_bolt %.1f %.1f %.1f", at.x + off, at.y, at.z));
                nextStrike += 4.0;
            }
            context.waitTick();
            context.runOnClient(this::look);
        }
        if (walk) context.getInput().releaseKey(o -> o.keyUp);
        if (sprint) context.getInput().releaseKey(o -> o.keySprint);
    }

    private long deviceNanos(ClientGameTestContext context) {
        return context.computeOnClient(client -> SoundClock.now());
    }

    private void mark(ClientGameTestContext context, String name) {
        part = name;
        markers.printf(Locale.ROOT, "%.3f %s%n", deviceNanos(context) / 1e9, name);
    }

    /** One tick's look at every Wavefront rain sound that is still playing. */
    private void look(Minecraft client) {
        if (client.player == null) return;
        if (tickTimes != null) tickTimes.printf(Locale.ROOT, "%.4f%n", SoundClock.now() / 1e9);
        Stats st = stats.computeIfAbsent(part, k -> new Stats());
        long now = SoundClock.now();
        long wall = System.nanoTime();
        if (st.ticks == 0) {
            st.firstNanos = now;
            st.firstWall = wall;
        }
        st.lastNanos = now;
        st.lastWall = wall;
        st.ticks++;
        long passedNow = wavefront.mc.AudioUpdates.passed.get(), skippedNow = wavefront.mc.AudioUpdates.skipped.get();
        if (lastPassed >= 0) {
            st.passed += passedNow - lastPassed;
            st.skipped += skippedNow - lastSkipped;
        }
        lastPassed = passedNow;
        lastSkipped = skippedNow;
        long taken = wavefront.mc.SoundRhythm.taken.get();
        if (lastTaken >= 0) st.taken += taken - lastTaken;
        lastTaken = taken;
        double round = wavefront.mc.Timings.lastRoundMillis();
        if (round != st.lastRound) {
            st.rounds++;
            st.roundSum += round;
            st.roundMost = Math.max(st.roundMost, round);
            st.lastRound = round;
        }
        Vec3 ear = client.player.getEyePosition();
        Map<RedPermeatedSoundInstance, double[]> seen = new HashMap<>();
        // Note blocks: when each new note is set to start, against when the game made it.
        for (RedPermeatedSoundInstance s : RaycastingHelper.soundPermInstanceMap.values()) {
            // (Only once its start has been set, which happens a tick or two after it is worked out.)
            if (s.getSource() != SoundSource.RECORDS || s.isFixedEcho() || s.getStartNanos() == 0L || !notesSeen.add(s)) continue;
            st.noteStarts.add(new long[]{s.getStartNanos(), s.getMadeAtNanos()});
        }
        st.holdSum += wavefront.mc.SoundRhythm.holdMillis();
        st.voiceSum += wavefront.mc.Voices.playing;
        if (wavefront.mc.Voices.playing > st.voiceMost) {
            st.voiceMost = wavefront.mc.Voices.playing;
            st.busiest = wavefront.mc.Voices.names;
        }
        st.echoVoiceSum += wavefront.mc.Voices.echoes + wavefront.mc.Voices.blasts;
        st.extrasLeftOut += wavefront.mc.Voices.leftOut.getAndSet(0);
        long flat = wavefront.mc.FlatRain.PLAYED.get();
        if (lastFlat >= 0) st.flatRain += flat - lastFlat;
        lastFlat = flat;
        for (RedPermeatedSoundInstance s : RaycastingHelper.soundPermInstanceMap.values()) {
            if (s.getSource() != SoundSource.WEATHER || s.isFixedEcho()) continue;
            if (!client.getSoundManager().isActive(s)) continue;
            float gain = read(gainField, s), gainHF = read(gainHFField, s);
            double loud = Math.max(1e-4, s.getVolume() * gain);
            double dx = s.getX() - ear.x, dy = s.getY() - ear.y, dz = s.getZ() - ear.z;
            double len = Math.max(1e-6, Math.sqrt(dx * dx + dy * dy + dz * dz));
            double[] state = {loud, dx / len, dy / len, dz / len};
            seen.put(s, state);
            st.soundTicks++;
            if (gain < 0.5f || gainHF < 0.5f) st.dulled++;
            if (gain < 0.2f) st.heavilyDulled++;
            double[] before = last.get(s);
            if (before == null) {
                st.started++;
                if (net.minecraft.client.resources.sounds.SoundInstance.class.isInstance(s)
                        && wavefront.mc.Platform.soundName(s).contains("rain")) {
                    long at = s.getStartNanos();
                    st.starts.add(at != 0L ? at : now);
                    // Vanilla: volume 0.2, falling off in a straight line to nothing at 16 blocks
                    // from where the game put the sound.
                    Vec3 o = s.getOriginalPosition();
                    double vanilla = 0.2 * Math.max(0, 1 - ear.distanceTo(o) / 16.0);
                    double heard = s.getVolume() * gain * Math.max(0, 1 - len / 16.0);
                    st.loudness.add(new double[]{heard, vanilla});
                    st.echoCopies += s.getEchoCopies().size();
                    st.rainSounds++;
                    st.bassSum += read(bassField, s);
                }
                continue;
            }
            st.changes++;
            double change = Math.abs(20 * Math.log10(loud / before[0]));
            st.sumAbsDb += change;
            if (change > 1) st.over1++;
            if (change > 3) st.over3++;
            if (change > 6) st.over6++;
            double dot = before[1] * state[1] + before[2] * state[2] + before[3] * state[3];
            if (dot < Math.cos(Math.toRadians(15))) st.turns++;
        }
        last.clear();
        last.putAll(seen);
    }

    private static float read(Field field, Object from) {
        try {
            return field == null ? 1f : field.getFloat(from);
        } catch (IllegalAccessException e) {
            return 1f;
        }
    }

    /**
     * How bunched up the rain sounds' starts are: the spread of how many start in each 100 ms,
     * relative to the average (about 0.85 for starts at random, 0 for perfectly even, and well
     * over 1 when they come in bursts), and the most in any 100 ms.
     */
    private static double[] bunching(List<Long> starts) {
        if (starts.size() < 5) return new double[]{0, 0};
        long first = starts.stream().mapToLong(Long::longValue).min().orElse(0);
        long last = starts.stream().mapToLong(Long::longValue).max().orElse(0);
        int bins = (int) Math.max(1, (last - first) / 100_000_000L + 1);
        int[] count = new int[bins];
        for (long at : starts) count[(int) Math.min(bins - 1, (at - first) / 100_000_000L)]++;
        double mean = starts.size() / (double) bins, var = 0;
        int most = 0;
        for (int c : count) {
            var += (c - mean) * (c - mean);
            most = Math.max(most, c);
        }
        return new double[]{Math.sqrt(var / bins) / Math.max(1e-9, mean), most};
    }

    private static double pct(List<Double> sorted, double p) {
        if (sorted.isEmpty()) return 0;
        return sorted.get(Math.min(sorted.size() - 1, (int) Math.floor(p * sorted.size())));
    }

    private void writeLoudness(Path file) {
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(file))) {
            w.println("part\train_sounds\techo_copies_each\tmean_bass_send\theard_p10\theard_p50\theard_p90\theard_max\tvanilla_p10\tvanilla_p50\tvanilla_p90\tsum_heard_vs_vanilla_db");
            for (Map.Entry<String, Stats> e : stats.entrySet()) {
                Stats s = e.getValue();
                if (s.loudness.isEmpty()) continue;
                List<Double> h = new ArrayList<>(), v = new ArrayList<>();
                double sh = 0, sv = 0;
                for (double[] x : s.loudness) {
                    h.add(x[0]);
                    v.add(x[1]);
                    sh += x[0] * x[0];
                    sv += x[1] * x[1];
                }
                h.sort(null);
                v.sort(null);
                w.printf(Locale.ROOT, "%s\t%d\t%.2f\t%.3f\t%.3f\t%.3f\t%.3f\t%.3f\t%.3f\t%.3f\t%.3f\t%.1f%n", e.getKey(), s.rainSounds,
                        s.echoCopies / (double) Math.max(1, s.rainSounds), s.bassSum / Math.max(1, s.rainSounds),
                        pct(h, 0.1), pct(h, 0.5), pct(h, 0.9), h.get(h.size() - 1), pct(v, 0.1), pct(v, 0.5), pct(v, 0.9),
                        10 * Math.log10(Math.max(1e-12, sh) / Math.max(1e-12, sv)));
            }
        } catch (IOException ignored) {
            // the recording is still there
        }
    }

    /** How evenly the mod starts the note block's notes (played every 0.4 s), and how long sounds are held. */
    private void writeRhythm(Path file) {
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(file))) {
            w.println("part\thold_ms\tnotes\tmedian_gap_ms\tspread_ms\toff_over_20ms\tworst_off_ms\tstarted_from_made_ms");
            for (Map.Entry<String, Stats> e : stats.entrySet()) {
                Stats s = e.getValue();
                List<long[]> n = new ArrayList<>(s.noteStarts);
                n.removeIf(x -> x[0] == 0L);
                n.sort((a, b) -> Long.compare(a[0], b[0]));
                if (n.size() < 4) continue;
                List<Double> gaps = new ArrayList<>();
                double sum = 0, lag = 0;
                int off = 0;
                double worst = 0;
                for (int i = 1; i < n.size(); i++) {
                    double g = (n.get(i)[0] - n.get(i - 1)[0]) / 1e6;
                    gaps.add(g);
                    sum += g;
                    double o = Math.abs(g - 400);
                    if (o > 20) off++;
                    worst = Math.max(worst, o);
                }
                for (long[] x : n) if (x[1] != 0L) lag += (x[0] - x[1]) / 1e6;
                double mean = sum / gaps.size(), var = 0;
                for (double g : gaps) var += (g - mean) * (g - mean);
                gaps.sort(null);
                w.printf(Locale.ROOT, "%s\t%.0f\t%d\t%.0f\t%.0f\t%.0f%%\t%.0f\t%.0f%n", e.getKey(), s.holdSum / Math.max(1, s.ticks), n.size(),
                        gaps.get(gaps.size() / 2), Math.sqrt(var / gaps.size()), 100.0 * off / gaps.size(), worst, lag / n.size());
            }
        } catch (IOException ignored) {
            // the recording is still there
        }
    }

    private void writeCounts(Path file) {
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(file))) {
            w.println("part\taudio_keeps_up\tvoices_mean\tvoices_most\techo_voices_mean\textras_left_out_per_s\tflat_rain_per_s\tchanges_passed_per_s\tleft_out_per_s\ttaken_in_per_s\tmod_weather_per_s\tmod_other_per_s\tmod_other_mean_volume\tvanilla_weather_per_s\tvanilla_other_per_s\tvanilla_other_mean_volume");
            for (Map.Entry<String, Stats> e : stats.entrySet()) {
                Stats s = e.getValue();
                double secs = Math.max(1e-6, (s.lastNanos - s.firstNanos) / 1e9);
                // The audio library's clock against the real one: below 1, it is not mixing fast
                // enough to keep up (a player hears that as stutter).
                double keepsUp = (s.lastNanos - s.firstNanos) / (double) Math.max(1L, s.lastWall - s.firstWall);
                w.printf(Locale.ROOT, "%s\t%.3f\t%.1f\t%d\t%.1f\t%.1f\t%.1f\t%.0f\t%.0f\t%.1f\t%.1f\t%.1f\t%.2f\t%.1f\t%.1f\t%.2f%n", e.getKey(), keepsUp,
                        s.voiceSum / (double) Math.max(1, s.ticks), s.voiceMost, s.echoVoiceSum / (double) Math.max(1, s.ticks), s.extrasLeftOut / secs, s.flatRain / secs, s.passed / secs, s.skipped / secs, s.taken / secs, s.modWeather / secs, s.modOther / secs,
                        s.modOtherVolume / Math.max(1, s.modOther), s.plainWeather / secs, s.plainOther / secs, s.plainOtherVolume / Math.max(1, s.plainOther));
            }
        } catch (IOException ignored) {
            // the recording is still there
        }
    }

    /** For each part, what was playing at the moment the most sounds played at once. */
    private void writeVoices(Path file) {
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(file))) {
            w.println("part\tmost_at_once\twhat (how many)");
            for (Map.Entry<String, Stats> e : stats.entrySet()) {
                List<Map.Entry<String, Integer>> what = new ArrayList<>(e.getValue().busiest.entrySet());
                what.sort((a, b) -> b.getValue() - a.getValue());
                StringBuilder line = new StringBuilder();
                for (Map.Entry<String, Integer> x : what) line.append(x.getKey().replace("minecraft:", "")).append(" ").append(x.getValue()).append(", ");
                w.printf(Locale.ROOT, "%s\t%d\t%s%n", e.getKey(), e.getValue().voiceMost, line);
            }
        } catch (IOException ignored) {
            // the recording is still there
        }
    }

    private void writeStats(Path file) {
        writeVoices(file.resolveSibling("voices.tsv"));
        writeLoudness(file.resolveSibling("loudness.tsv"));
        writeCounts(file.resolveSibling("counts.tsv"));
        writeRhythm(file.resolveSibling("rhythm.tsv"));
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(file))) {
            w.println("part\tbunching\tmost_in_100ms\tticks_per_s\tround_ms\tround_most_ms\tplaying\tstarted_per_s\tmean_change_db\tover_1db_per_s\tover_3db_per_s\tover_6db_per_s\tturns_over_15deg_per_s\tdulled\theavily_dulled");
            for (Map.Entry<String, Stats> e : stats.entrySet()) {
                Stats s = e.getValue();
                double secs = Math.max(1e-6, (s.lastNanos - s.firstNanos) / 1e9);
                double[] spread = bunching(s.starts);
                w.printf(Locale.ROOT, "%s\t%.2f\t%.0f\t%.1f\t%.0f\t%.0f\t%.1f\t%.1f\t%.2f\t%.1f\t%.1f\t%.1f\t%.1f\t%.2f\t%.2f%n",
                        e.getKey(), spread[0], spread[1], s.ticks / secs, s.roundSum / Math.max(1, s.rounds), s.roundMost,
                        s.soundTicks / (double) Math.max(1, s.ticks), s.started / secs,
                        s.sumAbsDb / Math.max(1, s.changes), s.over1 / secs, s.over3 / secs, s.over6 / secs, s.turns / secs,
                        s.dulled / (double) Math.max(1, s.soundTicks), s.heavilyDulled / (double) Math.max(1, s.soundTicks));
            }
        } catch (IOException ignored) {
            // the recording is still there
        }
    }
}
