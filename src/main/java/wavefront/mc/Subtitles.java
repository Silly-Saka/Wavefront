package wavefront.mc;

import com.redsmods.wavefront.config.Config;
import com.redsmods.wavefront.wrappers.RedPermeatedSoundInstance;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEventListener;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Makes Minecraft's own subtitles (the box in the corner) follow what the mod did to each sound.
 * The box, its place on screen and the wording of each subtitle stay the game's own, so resource
 * packs and other mods that change them still apply. What changes:
 * <ul>
 * <li>a subtitle appears when the sound reaches the listener, not when it is made;</li>
 * <li>a quieter sound is greyer, the way the game greys a subtitle that is about to go;</li>
 * <li>one word in brackets is added when walls clearly dulled the sound ("muffled") or movement
 *     clearly shifted its pitch ("higher-pitched", "lower-pitched": said that way so nobody
 *     reads them as louder and quieter);</li>
 * <li>a sound's echoes share one line of their own, marked "echo", and only when an echo is
 *     clearly there;</li>
 * <li>with Sound Dots on, a line takes the colour of that sound's dots.</li>
 * </ul>
 * Everything here runs on the game's main thread.
 */
public final class Subtitles {
    private Subtitles() {}

    /** A sound this many dB under full loudness is shown at its greyest. */
    private static final double FAINTEST_DB = 40.0;
    /** The greyest a quiet sound gets, as a share of the game's own brightness. */
    private static final float DIMMEST = 0.5f;
    /**
     * A pitch word is added once movement shifts the pitch by this share (2.2 percent: a closing
     * speed of about 7.5 blocks a second, faster than sprinting), and dropped again below the
     * second figure. The listener's own walking and running never get there.
     */
    private static final double SHIFT_ON = 0.022, SHIFT_OFF = 0.014;
    /**
     * When it is the sound's maker that is moving, less is enough: 1.5 percent, which is someone
     * sprinting more or less straight towards or away from the listener. Walking is still too slow.
     */
    private static final double MAKER_SHIFT_ON = 0.015, MAKER_SHIFT_OFF = 0.011;
    /**
     * An echo gets a subtitle when it is at least this loud to the listener, on the same 0 to 1
     * scale as other sounds: 0.06 is about 24 dB under full loudness. Fainter echoes are still
     * played, just not announced.
     */
    private static final float ECHO_HEARD = 0.06f;
    /** A playing sound's pitch has to stay changed for this many ticks before it is said. */
    private static final int STEADY_TICKS = 4;
    /** The same sound is not announced again sooner than this. */
    private static final long SAY_AGAIN_NANOS = 2_000_000_000L;
    /** How long a line's look is remembered. Longer than any subtitle stays up. */
    private static final long LOOK_NANOS = 30_000_000_000L;
    private static final long FRESH_NANOS = 3_000_000_000L;

    /** A subtitle held back until its sound arrives. */
    private record Waiting(RedPermeatedSoundInstance sound, long due) {}

    /** What is known about a sound that has (or will have) a subtitle. */
    private static final class Known {
        final WeighedSoundEvents set;
        final float range;
        /** Minecraft 26.4 passes one more thing along with a subtitle; it is handed back unchanged. */
        boolean flag;
        /** True for an echo of a sound: its line reads "... (echo)" and takes no other word. */
        boolean echo;
        boolean shown;
        int pitch, pitchSeen, pitchTicks;
        long lastSaid;

        Known(WeighedSoundEvents set, float range) {
            this.set = set;
            this.range = range;
        }
    }

    /** How one line should be drawn: its brightness, and its colour (or -1 for the game's own). */
    private record Look(float brightness, int rgb, long at) {}

    private static SoundEventListener overlay;
    private static boolean passing;
    private static final ArrayDeque<Waiting> WAITING = new ArrayDeque<>();
    private static final Map<SoundInstance, Known> KNOWN = new WeakHashMap<>();
    private static final Map<String, Look> LOOKS = new ConcurrentHashMap<>();

    public static boolean on() {
        Config cfg = Config.getInstance();
        return cfg.wavePhysics && cfg.physicsSubtitles;
    }

    // ------------------------------------------------------------------ worked out with each sound

    /** How loud a sound is to the listener after distance and walls, from 0 (nothing arrives) to 1. */
    public static float heard(float volume, AcousticSolver.Solved solved) {
        float range = 16f * Math.max(volume, 1f);
        return Math.min(1f, volume) * Math.max(0f, 1f - solved.pathLength / range) * Math.min(1f, Math.max(solved.gain, solved.bassSend));
    }

    /**
     * True if walls have clearly dulled the sound: something is in the way, and either its treble
     * is down to half or less (6 dB) compared with the rest, or all of it is down to 40 percent or
     * less (8 dB). A sound in plain view is never called muffled, however far away or under water.
     */
    public static boolean muffled(AcousticSolver.Solved solved) {
        return solved.blocked && (solved.gainHF < 0.5f || solved.gain < 0.4f);
    }

    // ------------------------------------------------------------------ from the game's subtitle box

    /**
     * Called when the game is about to add a subtitle. Returns true if this class has taken it
     * over: to show it later, to show it changed, or not to show it at all.
     */
    public static boolean intercept(SoundEventListener to, SoundInstance sound, WeighedSoundEvents set, float range) {
        return intercept(to, sound, set, range, false);
    }

    /** As above, with the extra flag Minecraft 26.4 sends along. */
    public static boolean intercept(SoundEventListener to, SoundInstance sound, WeighedSoundEvents set, float range, boolean flag) {
        if (passing) return false;
        overlay = to;
        if (!on() || !(sound instanceof RedPermeatedSoundInstance s) || set == null || set.getSubtitle() == null) return false;
        boolean echo = s.isFixedEcho();
        // Echoes: only ones that are clearly there, and not the ones that join a sound already
        // playing (a looping sound gains and loses those all the time). They all carry the same
        // words, so the game keeps them on one line however many surfaces they come off.
        if (echo && (s.getFollowSource() > 0 || s.getSubtitleHeard() < ECHO_HEARD)) return true;
        if (s.getSubtitleHeard() <= 0f) return true; // nothing of it reaches the listener
        Known known = new Known(set, range);
        known.flag = flag;
        known.echo = echo;
        KNOWN.put(s, known);
        float delay = Config.getInstance().soundDelay ? s.getDelaySeconds() : 0f;
        if (delay > 0.05f) {
            WAITING.add(new Waiting(s, System.nanoTime() + (long) (delay * 1e9)));
        } else {
            show(s, known, pitch(s, 0));
        }
        return true;
    }

    /** The colour to draw a subtitle line in, given the one the game was going to use. */
    public static int colour(Component text, int colour) {
        if (LOOKS.isEmpty() || text == null) return colour;
        try {
            String key = text.getString();
            Look look = LOOKS.get(key);
            if (look == null) return colour;
            if (!on() || System.nanoTime() - look.at > LOOK_NANOS) {
                LOOKS.remove(key);
                return colour;
            }
            int r = colour >> 16 & 255, g = colour >> 8 & 255, b = colour & 255;
            if (look.rgb >= 0) {
                r = r * (look.rgb >> 16 & 255) / 255;
                g = g * (look.rgb >> 8 & 255) / 255;
                b = b * (look.rgb & 255) / 255;
            }
            r = Math.round(r * look.brightness);
            g = Math.round(g * look.brightness);
            b = Math.round(b * look.brightness);
            return colour & 0xFF000000 | r << 16 | g << 8 | b;
        } catch (Throwable t) {
            return colour; // drawing must never break over this
        }
    }

    // ------------------------------------------------------------------ once a tick

    /** Shows the subtitles whose sounds have now arrived. */
    public static void tick() {
        if (WAITING.isEmpty()) return;
        long now = System.nanoTime();
        for (Iterator<Waiting> it = WAITING.iterator(); it.hasNext(); ) {
            Waiting w = it.next();
            if (now < w.due) continue;
            it.remove();
            Known known = KNOWN.get(w.sound);
            if (known != null && on()) show(w.sound, known, pitch(w.sound, 0));
        }
    }

    /**
     * Called every tick for a sound that is playing. If movement starts to shift its pitch
     * clearly, or the shift turns round (a minecart going past), its subtitle is shown again
     * with the new word.
     */
    public static void moving(RedPermeatedSoundInstance s) {
        if (overlay == null) return;
        Known known = KNOWN.get(s);
        if (known == null || !known.shown || !on()) return;
        int now = pitch(s, known.pitch);
        if (now == known.pitch) {
            known.pitchTicks = 0;
            return;
        }
        if (now != known.pitchSeen) {
            known.pitchSeen = now;
            known.pitchTicks = 0;
        }
        if (++known.pitchTicks < STEADY_TICKS) return;
        known.pitch = now;
        known.pitchTicks = 0;
        long time = System.nanoTime();
        if (now == 0 || time - known.lastSaid < SAY_AGAIN_NANOS) return;
        show(s, known, now);
    }

    /** Forgets everything, for leaving a world. */
    public static void clear() {
        WAITING.clear();
        KNOWN.clear();
        LOOKS.clear();
    }

    // ------------------------------------------------------------------ the details

    /**
     * Whether movement is shifting this sound's pitch clearly: 1 for higher, -1 for lower, 0 for
     * not enough to mention. Uses the same speeds the audio is given for the Doppler effect.
     *
     * @param was the answer last time, so the word does not flicker on and off near the limit
     */
    private static int pitch(RedPermeatedSoundInstance s, int was) {
        try {
            Config cfg = Config.getInstance();
            Minecraft client = Minecraft.getInstance();
            if (!cfg.doppler || cfg.dopplerStrength <= 0f || client.player == null) return 0;
            Vec3 listener = client.player.getEyePosition();
            Vec3 source = s.getOriginalPosition();
            Vec3 towards = listener.subtract(source);
            double distance = towards.length();
            if (distance < 2.0) return 0; // the listener's own sounds, and ones travelling with the listener
            double[] lv = Doppler.listenerVelocity();
            Vec3 sv = s.getSourceVelocity();
            if (sv.lengthSqr() > 120.0 * 120.0) sv = Vec3.ZERO; // a teleport, not movement
            // How fast the two are closing, in blocks a second. Positive: getting nearer, pitch up.
            double perBlock = cfg.dopplerStrength / Doppler.speedOfSound() / distance;
            double makerPart = (sv.x * towards.x + sv.y * towards.y + sv.z * towards.z) * perBlock;
            double shift = makerPart - (lv[0] * towards.x + lv[1] * towards.y + lv[2] * towards.z) * perBlock;
            // Said when the pitch really is shifted that much, whoever is moving; or when it is
            // shifted a little less and the sound's maker is the one doing the moving.
            double any = was > 0 ? SHIFT_OFF : SHIFT_ON, maker = was > 0 ? MAKER_SHIFT_OFF : MAKER_SHIFT_ON;
            if (shift >= any || (shift >= maker && makerPart >= maker)) return 1;
            any = was < 0 ? SHIFT_OFF : SHIFT_ON;
            maker = was < 0 ? MAKER_SHIFT_OFF : MAKER_SHIFT_ON;
            if (shift <= -any || (shift <= -maker && makerPart <= -maker)) return -1;
            return 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Hands one subtitle to the game's own subtitle box, with its word in brackets if it has one. */
    private static void show(RedPermeatedSoundInstance s, Known known, int pitch) {
        if (overlay == null) return;
        try {
            Component original = known.set.getSubtitle();
            if (original == null) return;
            List<Component> words = new ArrayList<>(2);
            if (known.echo) {
                words.add(Component.translatable("wavefront.subtitle.echo"));
            } else {
                if (s.isSubtitleMuffled()) words.add(Component.translatable("wavefront.subtitle.muffled"));
                if (pitch > 0) words.add(Component.translatable("wavefront.subtitle.higher"));
                if (pitch < 0) words.add(Component.translatable("wavefront.subtitle.lower"));
            }

            // With nothing to add, the game gets exactly what it would have had.
            Component text = original;
            WeighedSoundEvents set = known.set;
            if (words.size() == 1) text = Component.translatable("wavefront.subtitle.one", original, words.get(0));
            if (words.size() == 2) text = Component.translatable("wavefront.subtitle.two", original, words.get(0), words.get(1));
            if (text != original) set = Platform.subtitled(text);

            // 1 at full loudness, 0 at the faintest: the same scale the sound dots use.
            double strength = Math.max(0.0, Math.min(1.0, 1.0 + 20 * Math.log10(Math.max(1e-9, s.getSubtitleHeard())) / FAINTEST_DB));
            float brightness = (float) (DIMMEST + (1 - DIMMEST) * strength);
            int rgb = SoundDots.on() ? SoundDots.colour(s.getSource().name()) : -1;
            long now = System.nanoTime();
            String key = text.getString();
            Look before = LOOKS.get(key);
            // Two sounds with the same words share a line. It goes by the louder of them.
            if (before != null && now - before.at < FRESH_NANOS && before.brightness > brightness) {
                LOOKS.put(key, new Look(before.brightness, before.rgb, now));
            } else {
                LOOKS.put(key, new Look(brightness, rgb, now));
            }

            known.shown = true;
            known.pitch = pitch;
            known.lastSaid = now;
            passing = true;
            try {
                //? if >=26.4 {
                /*overlay.onPlaySound(s, set, known.range, known.flag);
                *///?} else if >=1.20.3 {
                overlay.onPlaySound(s, set, known.range);
                //?} else {
                /*overlay.onPlaySound(s, set);
                *///?}
            } finally {
                passing = false;
            }
        } catch (Throwable t) {
            passing = false; // subtitles are a help, not part of the sound: never let them break anything
        }
    }
}
