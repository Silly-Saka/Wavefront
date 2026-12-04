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
 * Alongside, every tick, it writes down what Wavefront is doing to each rain sound: how loud,
 * how dulled, where it is placed. That is for finding the cause of whatever the recording shows.
 */
public class RainListenTest implements FabricClientGameTest {
    /** How long each part lasts, in seconds of sound. */
    private static final double PART_SECONDS = Double.parseDouble(env("WAVEFRONT_LISTEN_SECONDS", "10"));

    private static String env(String name, String otherwise) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? otherwise : value;
    }

    private PrintWriter markers;
    private PrintWriter ticks;
    private String part = "start";
    private final Map<RedPermeatedSoundInstance, double[]> last = new HashMap<>();
    private static Field gainField;

    @Override
    public void runTest(ClientGameTestContext context) {
        Path out = Path.of(env("WAVEFRONT_LISTEN_OUT", "listen-out")).toAbsolutePath();
        try {
            Files.createDirectories(out);
            markers = new PrintWriter(Files.newBufferedWriter(out.resolve("markers.txt")), true);
            ticks = new PrintWriter(Files.newBufferedWriter(out.resolve("ticks.tsv")), true);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        ticks.println("seconds\tpart\tx\ty\tz\train_sounds\tnew\tgone\tmean_volume\tmin_volume\tmean_gain\tmuffled\tloudness_jumps\tdirection_jumps\tall_sounds");
        try {
            gainField = RedPermeatedSoundInstance.class.getDeclaredField("gain");
            gainField.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            gainField = null;
        }

        context.runOnClient(client -> {
            // Full volume, whatever the test framework set.
            for (SoundSource source : SoundSource.values()) {
                client.options.getSoundSourceOptionInstance(source).set(1.0);
            }
            client.options.renderDistance().set(2);
        });

        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            TestServerContext server = world.getServer();
            context.waitTicks(40);
            server.runCommand("weather rain 1000000");
            server.runCommand("time set noon");
            // Let the rain get going.
            context.waitTicks(100);

            boolean vanillaFirst = !"wavefront".equals(env("WAVEFRONT_LISTEN_ONLY", ""));
            if (vanillaFirst) {
                setVanilla(context, true);
                runParts(context, server, "vanilla");
            }
            if (!"vanilla".equals(env("WAVEFRONT_LISTEN_ONLY", ""))) {
                setVanilla(context, false);
                runParts(context, server, "wavefront");
            }
            mark(context, "-end");
        } finally {
            markers.close();
            ticks.close();
        }
    }

    /** Rain and thunder left to vanilla Minecraft (true), or worked on by Wavefront (false). */
    private void setVanilla(ClientGameTestContext context, boolean vanilla) {
        context.runOnClient(client -> {
            List<String> list = new ArrayList<>(Config.getInstance().soundBlacklist == null ? List.of() : Config.getInstance().soundBlacklist);
            list.removeIf(s -> s.equals("weather.rain") || s.equals("lightning_bolt"));
            if (vanilla) {
                list.add("weather.rain");
                list.add("lightning_bolt");
            }
            Config.getInstance().soundBlacklist = list;
        });
    }

    private void runParts(ClientGameTestContext context, TestServerContext server, String who) {
        // Settle: a second or two for sounds from the last part to die away.
        hold(context, who + "-settle", 2.0, 0, false, false);
        hold(context, who + "-still", PART_SECONDS, 0, false, false);
        hold(context, who + "-walk", PART_SECONDS, 0f, true, false);
        hold(context, who + "-sprint", PART_SECONDS, 180f, true, true);
        // Sprinting, with lightning striking 30 blocks to the side now and then.
        thunder(context, server, who + "-sprint-thunder", PART_SECONDS, 0f);
        hold(context, who + "-still-thunder-settle", 1.0, 0, false, false);
        thunderStill(context, server, who + "-still-thunder", PART_SECONDS);
    }

    private void hold(ClientGameTestContext context, String name, double seconds, float yaw, boolean walk, boolean sprint) {
        context.getInput().lookAt(yaw, 0f);
        if (walk) context.getInput().holdKey(o -> o.keyUp);
        if (sprint) context.getInput().holdKey(o -> o.keySprint);
        mark(context, name);
        long start = deviceNanos(context);
        while (deviceNanos(context) - start < seconds * 1e9) {
            context.waitTick();
            logTick(context);
        }
        if (walk) context.getInput().releaseKey(o -> o.keyUp);
        if (sprint) context.getInput().releaseKey(o -> o.keySprint);
    }

    private void thunder(ClientGameTestContext context, TestServerContext server, String name, double seconds, float yaw) {
        context.getInput().lookAt(yaw, 0f);
        context.getInput().holdKey(o -> o.keyUp);
        context.getInput().holdKey(o -> o.keySprint);
        mark(context, name);
        long start = deviceNanos(context);
        double nextStrike = 1.0;
        while (deviceNanos(context) - start < seconds * 1e9) {
            double at = (deviceNanos(context) - start) / 1e9;
            if (at >= nextStrike) {
                strike(context, server, 30);
                nextStrike += 4.0;
            }
            context.waitTick();
            logTick(context);
        }
        context.getInput().releaseKey(o -> o.keyUp);
        context.getInput().releaseKey(o -> o.keySprint);
    }

    private void thunderStill(ClientGameTestContext context, TestServerContext server, String name, double seconds) {
        mark(context, name);
        long start = deviceNanos(context);
        double nextStrike = 1.0;
        while (deviceNanos(context) - start < seconds * 1e9) {
            double at = (deviceNanos(context) - start) / 1e9;
            if (at >= nextStrike) {
                strike(context, server, 30);
                nextStrike += 4.0;
            }
            context.waitTick();
            logTick(context);
        }
    }

    private void strike(ClientGameTestContext context, TestServerContext server, double sideways) {
        Vec3 at = context.computeOnClient(client -> client.player.position());
        server.runCommand(String.format(Locale.ROOT, "summon minecraft:lightning_bolt %.1f %.1f %.1f", at.x + sideways, at.y, at.z));
    }

    private long deviceNanos(ClientGameTestContext context) {
        return context.computeOnClient(client -> SoundClock.now());
    }

    private void mark(ClientGameTestContext context, String name) {
        part = name;
        long now = deviceNanos(context);
        markers.printf(Locale.ROOT, "%.3f %s%n", now / 1e9, name);
    }

    private void logTick(ClientGameTestContext context) {
        String line = context.computeOnClient(this::describe);
        if (line != null) ticks.println(line);
    }

    private String describe(Minecraft client) {
        if (client.player == null) return null;
        Vec3 ear = client.player.getEyePosition();
        int rain = 0, fresh = 0, muffled = 0, loudJumps = 0, turnJumps = 0, all = 0;
        double volSum = 0, volMin = 1e9, gainSum = 0;
        Map<RedPermeatedSoundInstance, double[]> now = new HashMap<>();
        for (RedPermeatedSoundInstance s : RaycastingHelper.soundPermInstanceMap.values()) {
            if (s.isStopped()) continue;
            all++;
            if (s.getSource() != SoundSource.WEATHER) continue;
            rain++;
            float volume = s.getVolume();
            float gain = 1f;
            try {
                if (gainField != null) gain = gainField.getFloat(s);
            } catch (IllegalAccessException ignored) {
                // left at 1
            }
            double dx = s.getX() - ear.x, dy = s.getY() - ear.y, dz = s.getZ() - ear.z;
            double len = Math.max(1e-6, Math.sqrt(dx * dx + dy * dy + dz * dz));
            double[] state = {volume * gain, dx / len, dy / len, dz / len};
            now.put(s, state);
            double[] before = last.get(s);
            if (before == null) {
                fresh++;
            } else {
                double a = Math.max(1e-4, before[0]), b = Math.max(1e-4, state[0]);
                if (Math.abs(20 * Math.log10(b / a)) > 3.0) loudJumps++;
                double dot = before[1] * state[1] + before[2] * state[2] + before[3] * state[3];
                if (dot < Math.cos(Math.toRadians(15))) turnJumps++;
            }
            volSum += volume;
            volMin = Math.min(volMin, volume);
            gainSum += gain;
            if (s.isSubtitleMuffled()) muffled++;
        }
        int gone = 0;
        for (RedPermeatedSoundInstance s : last.keySet()) if (!now.containsKey(s)) gone++;
        last.clear();
        last.putAll(now);
        Vec3 p = client.player.position();
        return String.format(Locale.ROOT, "%.3f\t%s\t%.2f\t%.2f\t%.2f\t%d\t%d\t%d\t%.3f\t%.3f\t%.3f\t%d\t%d\t%d\t%d",
                SoundClock.now() / 1e9, part, p.x, p.y, p.z, rain, fresh, gone,
                rain == 0 ? 0 : volSum / rain, rain == 0 ? 0 : volMin, rain == 0 ? 0 : gainSum / rain,
                muffled, loudJumps, turnJumps, all);
    }
}
