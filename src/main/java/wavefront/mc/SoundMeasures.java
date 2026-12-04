package wavefront.mc;

import com.redsmods.wavefront.WavefrontMod;
import com.redsmods.wavefront.config.Config;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import wavefront.acoustics.SoundShape;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Listens to sound files so the mod can tell a bang by what it sounds like (see
 * {@link SoundShape}) rather than by its name.
 *
 * A file is opened and measured the first time one of its sounds is played, on a thread of its
 * own so the game never waits for it. That takes from a few thousandths of a second to about a
 * tenth, most of all for the very first file. The rumble after a bang only begins a tenth of a
 * second after the bang itself, so the mod can wait that long for the answer before deciding
 * (see RaycastingHelper). The answers are also kept in a small file next to the mod's
 * settings, so from the second time the game is run they are there at once.
 *
 * Some mods do not keep their sounds where the game looks for sound files (a gun mod that
 * reads them out of its own packs, say). Those cannot be opened here, and for them the mod
 * goes by name and loudness as it did before.
 */
public final class SoundMeasures {
    private SoundMeasures() {}

    /** Changes when the way of measuring does, so answers kept from an older way are not used. */
    private static final String KEPT_AS = "# Wavefront sound measurements, kind 1";
    /** A file measured as "cannot be opened". */
    private static final SoundShape.Measure UNREADABLE = new SoundShape.Measure(-1, 0, 0);
    /**
     * Only this much of the start of a recording is read (seconds). Whether it is a bang shows
     * in its first moments, and reading all of a long recording takes several times as long.
     */
    private static final double LOOK = 1.5;
    private static final long SAVE_EVERY_NANOS = 15_000_000_000L;

    private static final Map<String, SoundShape.Measure> measured = new ConcurrentHashMap<>();
    private static final Map<String, SoundShape.Measure> kept = new ConcurrentHashMap<>();
    private static final Set<String> asked = ConcurrentHashMap.newKeySet();
    private static ExecutorService worker;
    private static volatile boolean changed;
    private static volatile long savedAt;

    private static synchronized ExecutorService worker() {
        if (worker == null) {
            worker = Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "Wavefront sound measuring");
                thread.setDaemon(true);
                thread.setPriority(Thread.NORM_PRIORITY - 1);
                return thread;
            });
        }
        return worker;
    }

    /** The name a sound's file goes by, such as "minecraft:sounds/random/explode1.ogg". */
    private static String fileOf(Sound sound) {
        return sound == null ? null : String.valueOf(sound.getPath());
    }

    /**
     * Called when a sound is about to be worked on: has its file measured if that has not been
     * done yet. Costs nothing to speak of on the calling thread.
     */
    public static void want(SoundInstance instance) {
        try {
            Config cfg = Config.getInstance();
            if (!cfg.blastWave || !cfg.waveBass) return;
            // Only short one-off sounds can be bangs.
            if (instance instanceof TickableSoundInstance || instance.isLooping()) return;
            Sound sound = instance.getSound();
            if (sound == null || sound.shouldStream()) return;
            String file = fileOf(sound);
            if (file == null || !asked.add(file)) return;
            worker().execute(() -> measure(file));
        } catch (Throwable ignored) {
            // the sound simply goes unmeasured
        }
    }

    /** What this sound's recording is like, or null if that is not known (yet, or at all). */
    public static SoundShape.Measure of(Sound sound) {
        String file = fileOf(sound);
        if (file == null) return null;
        SoundShape.Measure m = measured.get(file);
        if (m == null) m = kept.get(file);
        return m == null || m == UNREADABLE || m.peak() < 0 ? null : m;
    }

    /** True while this sound's recording is being listened to for the first time and no answer is to hand. */
    public static boolean pending(Sound sound) {
        String file = fileOf(sound);
        return file != null && asked.contains(file) && !measured.containsKey(file) && !kept.containsKey(file);
    }

    private static void measure(String file) {
        SoundShape.Measure m;
        try {
            m = read(file);
        } catch (Throwable t) {
            m = UNREADABLE;
        }
        measured.put(file, m);
        if (m != UNREADABLE) {
            SoundShape.Measure before = kept.put(file, m);
            if (before == null || Math.abs(before.bass() - m.bass()) > 0.002 || Math.abs(before.attack() - m.attack()) > 0.0005) changed = true;
        }
        if (changed && System.nanoTime() - savedAt > SAVE_EVERY_NANOS) save();
    }

    /** Opens one sound file with the game's own reader and measures it. */
    private static SoundShape.Measure read(String file) throws Exception {
        try (InputStream in = Platform.open(file)) {
            // The game changed its reader for sound files in Minecraft 1.20.5.
            //? if >=1.20.5 {
            try (net.minecraft.client.sounds.FiniteAudioStream stream = new net.minecraft.client.sounds.JOrbisAudioStream(in)) {
            //?} else {
            /*try (com.mojang.blaze3d.audio.OggAudioStream stream = new com.mojang.blaze3d.audio.OggAudioStream(in)) {
            *///?}
                javax.sound.sampled.AudioFormat format = stream.getFormat();
                int channels = format.getChannels(), rate = (int) format.getSampleRate();
                if (format.getSampleSizeInBits() != 16 || channels < 1 || rate < 1000) return UNREADABLE;
                int wanted = (int) (rate * LOOK) * channels;
                ByteBuffer recording = stream.read(wanted * 2);
                ShortBuffer shorts = recording.duplicate().order(format.isBigEndian() ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN).asShortBuffer();
                short[] samples = new short[Math.min(shorts.remaining(), wanted)];
                shorts.get(samples);
                return SoundShape.measure(samples, channels, rate);
            }
        }
    }

    // ------------------------------------------------------------------ kept between sessions

    private static Path keptIn() {
        return Platform.configDir().resolve("wavefront-sound-measurements.txt");
    }

    /**
     * Called when the sound engine starts, which is also whenever resource packs are reloaded:
     * forgets this session's measurements (the files may have changed) and reads the kept ones,
     * which stand in until each file has been measured afresh.
     */
    public static void reset() {
        measured.clear();
        asked.clear();
        try {
            Path path = keptIn();
            if (kept.isEmpty() && Files.isRegularFile(path)) {
                List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
                if (!lines.isEmpty() && lines.get(0).equals(KEPT_AS)) {
                    for (String line : lines) {
                        String[] parts = line.split("\t");
                        if (parts.length != 4) continue;
                        kept.put(parts[0], new SoundShape.Measure(Double.parseDouble(parts[1]), Double.parseDouble(parts[2]), Double.parseDouble(parts[3])));
                    }
                }
            }
        } catch (Throwable ignored) {
            // nothing kept: every file is measured as it comes up
        }
    }

    /** Writes the measurements out, if any have changed. */
    public static synchronized void save() {
        if (!changed) return;
        changed = false;
        savedAt = System.nanoTime();
        try {
            List<String> lines = new ArrayList<>();
            lines.add(KEPT_AS);
            lines.add("# Made by the mod. Safe to delete: it is made again as sounds are played.");
            List<String> files = new ArrayList<>(kept.keySet());
            java.util.Collections.sort(files);
            for (String file : files) {
                SoundShape.Measure m = kept.get(file);
                if (m == null || m.peak() < 0 || file.indexOf('\t') >= 0) continue;
                lines.add(String.format(Locale.ROOT, "%s\t%.4f\t%.4f\t%.4f", file, m.peak(), m.attack(), m.bass()));
            }
            Path path = keptIn();
            Files.createDirectories(path.getParent());
            Path draft = path.resolveSibling(path.getFileName() + ".tmp");
            Files.write(draft, lines, StandardCharsets.UTF_8);
            Files.move(draft, path, StandardCopyOption.REPLACE_EXISTING);
        } catch (Throwable ignored) {
            // not kept this time: the files are simply measured again next session
        }
    }

    // ------------------------------------------------------------------ at start-up

    /**
     * Measures one of the game's own explosion recordings and writes a line about it to the
     * game's log. This shows that sound files can be opened and read on this version of the
     * game, and how long one takes.
     */
    public static void reportStartUp() {
        try {
            worker().execute(() -> {
                String file = "minecraft:sounds/random/explode1.ogg";
                try {
                    long start = System.nanoTime();
                    SoundShape.Measure m = read(file);
                    double first = (System.nanoTime() - start) / 1e6;
                    if (m == UNREADABLE) throw new IllegalStateException("not a kind of recording the mod can read");
                    // The first file read is the slowest by far: Java has not yet sped the reader
                    // up. Reading it a few more times here does that speeding-up now, so the first
                    // real sound does not pay for it, and shows what a later file costs.
                    double later = first;
                    for (int again = 0; again < 4; again++) {
                        start = System.nanoTime();
                        read(file);
                        later = (System.nanoTime() - start) / 1e6;
                    }
                    WavefrontMod.DEBUG_LOGGER.info(String.format(Locale.ROOT,
                            "Wavefront: sound measuring ready (an explosion measures as sudden %.2f, bass %.3f, a full bang: %s; took %.1f ms the first time, %.1f ms the fifth)",
                            m.sudden(), m.bass(), m.bang(4f) >= 1.0 ? "yes" : "NO", first, later));
                } catch (Throwable t) {
                    WavefrontMod.DEBUG_LOGGER.warn("Wavefront: sound measuring NOT WORKING, bangs are told by name instead: {}", String.valueOf(t));
                }
            });
        } catch (Throwable ignored) {
            // no line in the log, nothing else lost
        }
    }
}
