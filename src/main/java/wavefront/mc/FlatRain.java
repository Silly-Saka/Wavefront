package wavefront.mc;

import com.redsmods.wavefront.config.Config;
import net.minecraft.client.resources.sounds.Sound;
import org.lwjgl.BufferUtils;
import org.lwjgl.openal.AL10;
import wavefront.acoustics.Panning;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Rain without Directional Audio, while everything else keeps it.
 *
 * With Directional Audio on, the audio library shapes every sound playing for each ear
 * separately, and in heavy rain there are dozens of rain sounds at once: on a player's computer
 * that was more than it could mix in time, heard as all the sound lagging. Rain is a wash of
 * drops from all round, so where each one is above, below, in front or behind cannot be told
 * anyway; what can be heard is left against right.
 *
 * So each rain recording is also kept as a few ready-made stereo copies, panned to fixed places
 * from full left to full right ({@link Panning}), and a rain sound plays the copy nearest its
 * side, sent straight to the two ears. That skips the per-ear shaping, which is the costly part.
 * Everything the mod does to the sound still applies: its loudness, its muffling, its reverb.
 * Only while Directional Audio is on; with it off every sound is panned this way already.
 *
 * A drop that is playing keeps its side if the listener turns; each lasts a second or two, and
 * the new ones come from the right side.
 */
public final class FlatRain {
    private FlatRain() {}

    /** The audio library's switch for "send a stereo sound straight to the two ears" (AL_DIRECT_CHANNELS_SOFT). */
    private static final int AL_DIRECT_CHANNELS_SOFT = 0x1033;
    /** Recordings longer than this are not copied (rain sounds are a second or two). */
    private static final int MOST_SECONDS = 8;

    private record Recording(short[] samples, int rate) {}

    private static final Map<String, Recording> RECORDINGS = new ConcurrentHashMap<>();
    private static final Set<String> ASKED = ConcurrentHashMap.newKeySet();
    private static final Set<String> UNREADABLE = ConcurrentHashMap.newKeySet();
    /** Stereo copies made so far: file and place to the audio library's buffer. */
    private static final Map<String, Integer> BUFFERS = new ConcurrentHashMap<>();
    /** Sources given a rain sound to play this way: the source to its file and place. */
    private static final Map<Integer, String> ASSIGNED = new ConcurrentHashMap<>();
    /** Sources last left sending straight to the ears, to be put back for their next sound. */
    private static final Set<Integer> DIRECT = ConcurrentHashMap.newKeySet();
    private static volatile ExecutorService worker;
    /** How many rain sounds have been played this way, for the listening test. */
    public static final java.util.concurrent.atomic.AtomicLong PLAYED = new java.util.concurrent.atomic.AtomicLong();

    /** Whether rain is played this way now: the setting is on and so is Directional Audio. */
    public static boolean active() {
        return Config.getInstance().flatRain && Voices.headphones();
    }

    /**
     * Called when a rain sound is about to be made: the place to play it from (0 to
     * {@link Panning#STEPS} - 1), or -1 to play it as usual, which it is until its recording has
     * been read (in the background, the first time each is asked for).
     */
    public static int placeFor(Sound sound, double dx, double dz, float yaw) {
        if (!active() || sound == null || sound.shouldStream()) return -1;
        String file = String.valueOf(sound.getPath());
        if (!RECORDINGS.containsKey(file)) {
            if (!UNREADABLE.contains(file) && ASKED.add(file)) worker().execute(() -> read(file));
            return -1;
        }
        return Panning.step(Panning.sideOf(dx, dz, yaw, SourceSize.RAIN));
    }

    /** Called as a channel is given to a sound: notes whether it plays a rain sound this way. */
    public static void handedOut(int source, Sound sound, int place) {
        if (place >= 0 && sound != null) ASSIGNED.put(source, sound.getPath() + "#" + place);
        else ASSIGNED.remove(source);
    }

    /**
     * Called as the game puts a recording on a channel. Returns true if a stereo copy was put
     * on it instead, on the thread that plays sounds.
     */
    public static boolean attach(int source) {
        String key = ASSIGNED.remove(source);
        try {
            if (key == null) {
                if (DIRECT.remove(source)) AL10.alSourcei(source, AL_DIRECT_CHANNELS_SOFT, AL10.AL_FALSE);
                return false;
            }
            Integer buffer = BUFFERS.get(key);
            if (buffer == null) {
                int hash = key.lastIndexOf('#');
                Recording r = RECORDINGS.get(key.substring(0, hash));
                if (r == null) return false;
                buffer = makeCopy(r, Integer.parseInt(key.substring(hash + 1)));
                if (buffer == 0) return false;
                BUFFERS.put(key, buffer);
            }
            AL10.alSourcei(source, AL10.AL_BUFFER, buffer);
            AL10.alSourcei(source, AL_DIRECT_CHANNELS_SOFT, AL10.AL_TRUE);
            DIRECT.add(source);
            boolean ok = AL10.alGetError() == AL10.AL_NO_ERROR;
            if (ok) PLAYED.incrementAndGet();
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    private static int makeCopy(Recording r, int place) {
        double[] lr = Panning.gains(place);
        ShortBuffer stereo = BufferUtils.createShortBuffer(r.samples.length * 2);
        for (short s : r.samples) {
            stereo.put((short) Math.round(s * lr[0]));
            stereo.put((short) Math.round(s * lr[1]));
        }
        stereo.flip();
        int buffer = AL10.alGenBuffers();
        AL10.alBufferData(buffer, AL10.AL_FORMAT_STEREO16, stereo, r.rate);
        if (AL10.alGetError() != AL10.AL_NO_ERROR) {
            AL10.alDeleteBuffers(buffer);
            return 0;
        }
        return buffer;
    }

    /** Reads one recording to mono samples, in the background. */
    private static void read(String file) {
        try (InputStream in = Platform.open(file)) {
            //? if >=1.20.5 {
            try (net.minecraft.client.sounds.FiniteAudioStream stream = new net.minecraft.client.sounds.JOrbisAudioStream(in)) {
            //?} else {
            /*try (com.mojang.blaze3d.audio.OggAudioStream stream = new com.mojang.blaze3d.audio.OggAudioStream(in)) {
            *///?}
                javax.sound.sampled.AudioFormat format = stream.getFormat();
                int channels = format.getChannels(), rate = (int) format.getSampleRate();
                if (format.getSampleSizeInBits() != 16 || channels != 1 || rate < 1000) {
                    UNREADABLE.add(file);
                    return;
                }
                ByteBuffer bytes = stream.read(rate * MOST_SECONDS * 2);
                ShortBuffer shorts = bytes.duplicate().order(format.isBigEndian() ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN).asShortBuffer();
                short[] samples = new short[shorts.remaining()];
                shorts.get(samples);
                if (samples.length == 0) {
                    UNREADABLE.add(file);
                    return;
                }
                RECORDINGS.put(file, new Recording(samples, rate));
            }
        } catch (Throwable t) {
            UNREADABLE.add(file);
        }
    }

    private static ExecutorService worker() {
        ExecutorService w = worker;
        if (w != null) return w;
        synchronized (FlatRain.class) {
            if (worker == null) {
                worker = Executors.newSingleThreadExecutor(task -> {
                    Thread thread = new Thread(task, "Wavefront rain copies");
                    thread.setDaemon(true);
                    thread.setPriority(Thread.MIN_PRIORITY);
                    return thread;
                });
            }
            return worker;
        }
    }

    /**
     * Forgets the stereo copies, when the sound engine starts over: they belonged to the old
     * audio device. The recordings read are kept unless resource packs changed them.
     */
    public static void reset() {
        BUFFERS.clear();
        ASSIGNED.clear();
        DIRECT.clear();
        RECORDINGS.clear();
        ASKED.clear();
        UNREADABLE.clear();
    }
}
