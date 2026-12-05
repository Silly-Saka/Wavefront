package wavefront.acoustics;

/**
 * How a voice comes out of a mouth: strongest straight ahead, quieter and duller behind. The
 * head and body are in the way of the high notes, while low notes wrap round them. Measured on
 * people talking, straight behind the speaker the middle of the voice (1 to 2 kHz) is about
 * 4 to 6 dB down and the top (4 to 8 kHz) 9 to 12 dB down, with the bass hardly changed; to the
 * side it is about half that. Animals' calls are taken to work the same way.
 */
public final class Directivity {
    private Directivity() {}

    /** Loss in dB for each band, straight behind the speaker. */
    public static final double[] BEHIND_DB = {0.0, 0.0, 1.0, 2.0, 4.0, 6.0, 9.0, 12.0};

    /**
     * Loss in dB for each band, given the cosine of the angle between the way the speaker faces
     * and the way to the listener (1 in front, 0 to the side, -1 behind).
     */
    public static double[] lossDb(double cosine) {
        double c = Math.max(-1.0, Math.min(1.0, cosine));
        double behind = (1.0 - c) / 2.0;
        double[] loss = new double[Bands.COUNT];
        for (int b = 0; b < Bands.COUNT; b++) loss[b] = BEHIND_DB[b] * behind;
        return loss;
    }

    /**
     * The same as the three numbers the audio engine works with: {overall volume, bass and
     * treble relative to it}, each a factor on the sound's amplitude.
     */
    public static double[] factors(double cosine) {
        double[] loss = lossDb(cosine);
        double[] e = new double[Bands.COUNT];
        for (int b = 0; b < Bands.COUNT; b++) e[b] = Bands.dbToEnergy(loss[b]);
        double middle = Math.sqrt((e[3] + e[4] + e[5]) / 3.0);
        double bass = Math.sqrt((e[0] + e[1] + e[2]) / 3.0);
        double treble = Math.sqrt((e[6] + e[7]) / 2.0);
        return new double[]{middle, bass / middle, treble / middle};
    }
}
