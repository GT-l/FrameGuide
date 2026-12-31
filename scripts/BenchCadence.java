import com.frameguide.Cadence;
import com.frameguide.ClipInspectionKt;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;

/** Host benchmark for the same timestamp arithmetic used after Finalize, excluding the platform extractor. */
class BenchCadence {
    private static int inspect(long durationUs) {
        int count = 0;
        for (long start : ClipInspectionKt.samplePositions(durationUs)) {
            var pts = new ArrayList<Long>(120);
            for (int i = 0; i < 120; i++) {
                // Deliberately reorder pairs of frames, as a decoder might receive them.
                pts.add(start + (i ^ 1) * 1_000_000L / 60);
            }
            Cadence c = ClipInspectionKt.cadence(pts);
            if (c == null || c.warning(60) || Math.abs(c.getFps() - 60) > .001)
                throw new AssertionError("unexpected timing result");
            count += c.getSamples();
        }
        return count;
    }

    public static void main(String[] args) {
        for (long seconds : new long[]{4, 1200, 7200}) {
            long[] nanos = new long[2000];
            int samples = seconds == 4 ? 120 : 360;
            for (int i = -500; i < nanos.length; i++) {
                long begin = System.nanoTime();
                if (inspect(seconds * 1_000_000L) != samples) throw new AssertionError("unbounded sampling");
                if (i >= 0) nanos[i] = System.nanoTime() - begin;
            }
            Arrays.sort(nanos);
            System.out.printf(Locale.ROOT, "%ds %d samples median=%.2fus p95=%.2fus%n",
                    seconds, samples, nanos[999] / 1000., nanos[1899] / 1000.);
        }
    }
}
