package wavefront.mc;

import net.minecraft.world.phys.Vec3;

/**
 * How the server writes down a worked-out sound to send it to a player (serverCalculations), and
 * how the player's game reads it back. Plain text, numbers in base 36 to keep it short: about 80
 * characters a sound. Fields, separated by commas:
 *
 * <pre>
 * sound x,y,z   listener x,y,z   (in eighths of a block, as the game sends sound positions)
 * gain, bass, treble, bass send   (thousandths)
 * heard-from x,y,z   (eighths of a block)
 * path length (tenths of a block), seconds (thousandths)
 * flags: b blocked, t through blocks, w wave bass; then the thud spot x,y,z if t
 * </pre>
 *
 * Server-safe: nothing here belongs to the player's game.
 */
public final class SolvedCode {
    private SolvedCode() {}

    public static void write(StringBuilder out, Vec3 source, Vec3 listener, AcousticSolver.Solved r) {
        eighths(out, source);
        out.append(',');
        eighths(out, listener);
        out.append(',').append(num(r.gain * 1000)).append(',').append(num(r.gainLF * 1000)).append(',').append(num(r.gainHF * 1000))
                .append(',').append(num(r.bassSend * 1000)).append(',');
        eighths(out, r.position);
        out.append(',').append(num(r.pathLength * 10)).append(',').append(num(r.seconds * 1000)).append(',');
        if (r.blocked) out.append('b');
        if (r.waveBass) out.append('w');
        if (r.throughBlocks && r.thudFrom != null) {
            out.append('t').append(',');
            eighths(out, r.thudFrom);
        }
    }

    /** One sound as read back: where it was, where the listener was, and the answer. */
    public record Entry(Vec3 source, Vec3 listener, AcousticSolver.Solved solved) {}

    /** Reads one sound, or null if it is not one. */
    public static Entry read(String text) {
        String[] f = text.split(",");
        if (f.length < 16) return null;
        Vec3 source = vec(f, 0), listener = vec(f, 3);
        float gain = val(f[6]) / 1000f, lf = val(f[7]) / 1000f, hf = val(f[8]) / 1000f, bassSend = val(f[9]) / 1000f;
        Vec3 from = vec(f, 10);
        float length = val(f[13]) / 10f, seconds = val(f[14]) / 1000f;
        String flags = f[15];
        AcousticSolver.Solved s = new AcousticSolver.Solved(from, gain, lf, hf, length, seconds);
        s.bassSend = bassSend;
        s.blocked = flags.indexOf('b') >= 0;
        s.waveBass = flags.indexOf('w') >= 0;
        if (flags.indexOf('t') >= 0 && f.length >= 19) {
            s.throughBlocks = true;
            s.thudFrom = vec(f, 16);
        }
        return new Entry(source, listener, s);
    }

    private static void eighths(StringBuilder out, Vec3 v) {
        out.append(num(v.x * 8)).append(',').append(num(v.y * 8)).append(',').append(num(v.z * 8));
    }

    private static String num(double v) {
        return Long.toString(Math.round(v), 36);
    }

    private static float val(String s) {
        return Long.parseLong(s, 36);
    }

    private static Vec3 vec(String[] f, int at) {
        return new Vec3(Long.parseLong(f[at], 36) / 8.0, Long.parseLong(f[at + 1], 36) / 8.0, Long.parseLong(f[at + 2], 36) / 8.0);
    }
}
