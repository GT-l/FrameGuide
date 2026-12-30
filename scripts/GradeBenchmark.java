import com.frameguide.CubeLut;
import com.frameguide.ExportColors;
import java.util.Arrays;
import java.util.Random;

/** Host CPU comparison only. Build :app:compileDebugKotlin first. See docs/CANDIDATE_038.md. */
class GradeBenchmark {
    private static final CubeLut LUT = CubeLut.Companion.preset("film");
    private static final int[] stripe = new int[48000];
    private static final int[] buffer = new int[stripe.length];

    private static long render(boolean cached) {
        ExportColors mapper = cached ? new ExportColors(LUT, .75f) : null;
        long total = 0;
        for (int row = 0; row < 250; row++) {
            for (int i = 0; i < buffer.length; i++) buffer[i] = (stripe[i] + row) | 0xff000000;
            if (cached) mapper.map(buffer, buffer.length);
            else for (int i = 0; i < buffer.length; i++) buffer[i] = LUT.color(buffer[i], .75f);
            for (int pixel : buffer) total += pixel;
        }
        return total;
    }

    public static void main(String[] args) {
        for (String mode : new String[]{"gray", "gradient", "noise"}) {
            Random random = new Random(17);
            for (int i = 0; i < stripe.length; i++) {
                stripe[i] = switch (mode) {
                    case "gray" -> i % 256 * 65793;
                    case "gradient" -> (i % 4000 / 32) * 65793 + random.nextInt(32) * 256 + random.nextInt(8);
                    default -> random.nextInt(1 << 24);
                };
            }
            long expected = render(false);
            if (render(true) != expected) throw new AssertionError(mode);
            long[][] times = new long[2][5];
            for (int trial = 0; trial < times[0].length; trial++) {
                for (int path = 0; path < 2; path++) {
                    long start = System.nanoTime();
                    if (render(path == 1) != expected) throw new AssertionError(mode);
                    times[path][trial] = (System.nanoTime() - start) / 1_000_000;
                }
            }
            for (long[] path : times) Arrays.sort(path);
            System.out.printf("%s median ms: scalar=%d export=%d%n", mode, times[0][2], times[1][2]);
        }
    }
}
