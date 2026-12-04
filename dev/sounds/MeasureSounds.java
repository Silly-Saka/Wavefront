import wavefront.acoustics.SoundShape;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * A tool for setting the numbers in SoundShape: measures every .wav file under a folder and
 * prints one line for each, most bang-like first. Used by the "Measure the game's sounds"
 * workflow on GitHub, which fetches the game's own sound files and turns them into .wav first.
 */
public class MeasureSounds {
    record Row(String name, SoundShape.Measure m, double seconds, double micros) {}

    public static void main(String[] args) throws IOException {
        Path root = Path.of(args[0]);
        List<Row> rows = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".wav"))::iterator) {
                try {
                    byte[] all = Files.readAllBytes(file);
                    ByteBuffer b = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN);
                    int channels = 0, rate = 0, dataAt = -1, dataLength = 0;
                    int at = 12; // after "RIFF", the size and "WAVE"
                    while (at + 8 <= all.length) {
                        String id = new String(all, at, 4, java.nio.charset.StandardCharsets.US_ASCII);
                        int size = b.getInt(at + 4);
                        if (id.equals("fmt ")) {
                            channels = b.getShort(at + 10);
                            rate = b.getInt(at + 12);
                        } else if (id.equals("data")) {
                            dataAt = at + 8;
                            dataLength = Math.min(size < 0 ? Integer.MAX_VALUE : size, all.length - dataAt);
                            break;
                        }
                        at += 8 + size + (size & 1);
                    }
                    if (dataAt < 0 || channels < 1) continue;
                    short[] samples = new short[dataLength / 2];
                    for (int i = 0; i < samples.length; i++) samples[i] = b.getShort(dataAt + 2 * i);
                    SoundShape.measure(samples, channels, rate); // once to warm up
                    long start = System.nanoTime();
                    SoundShape.Measure m = SoundShape.measure(samples, channels, rate);
                    double micros = (System.nanoTime() - start) / 1000.0;
                    rows.add(new Row(root.relativize(file).toString().replace(".wav", ""), m, samples.length / (double) channels / rate, micros));
                } catch (Exception e) {
                    System.out.println("could not read " + file + ": " + e);
                }
            }
        }
        rows.sort((a, c) -> {
            int byBang = Double.compare(c.m.bang(1f), a.m.bang(1f));
            return byBang != 0 ? byBang : Double.compare(c.m.bass() * c.m.sudden(), a.m.bass() * a.m.sudden());
        });
        System.out.println("bang\tsudden\tattack_ms\tbass\tpeak\tlength_s\tmeasure_us\tname");
        double slowest = 0, total = 0;
        for (Row r : rows) {
            System.out.printf("%.2f\t%.2f\t%.1f\t%.3f\t%.2f\t%.2f\t%.0f\t%s%n", r.m.bang(1f), r.m.sudden(), r.m.attack() * 1000, r.m.bass(), r.m.peak(), r.seconds, r.micros, r.name);
            slowest = Math.max(slowest, r.micros);
            total += r.micros;
        }
        System.out.printf("%d sounds; measuring took %.0f microseconds on average, %.0f at most%n", rows.size(), rows.isEmpty() ? 0 : total / rows.size(), slowest);
    }
}
