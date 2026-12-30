import com.frameguide.CubeLut;
import com.frameguide.Develop;
import com.frameguide.ExportColors;
import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.Random;

/** Repeatable 12 MP fallback kernel benchmark. No Android bitmap or JPEG allocations. */
class BenchExport {
    private static long process(CubeLut lut, Develop tone) {
        ExportColors colors = new ExportColors(lut, .75f, tone);
        Random rng = new Random(17);
        int[] stripe = new int[48000];
        long sum = 0;
        for (int band = 0; band < 250; band++) {
            for (int i = 0; i < stripe.length; i++) stripe[i] = rng.nextInt() | 0xff000000;
            colors.map(stripe, stripe.length);
            for (int pixel : stripe) sum += pixel;
        }
        return sum;
    }

    public static void main(String[] args) {
        byte[] data = ("LUT_3D_SIZE 65\n" + "0 0 0\n".repeat(65*65*65)).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        CubeLut lut = CubeLut.Companion.parse(new ByteArrayInputStream(data));
        float[] values = lut.getData();
        for (int i = 0; i < values.length; i += 4) {
            int index = i / 4;
            values[i] = (index % 65) / 64f;
            values[i+1] = ((index / 65) % 65) / 64f;
            values[i+2] = (index / (65*65)) / 64f;
        }
        for (float bias : new float[]{0f, .12f}) {
            Develop tone = new Develop(bias,-bias,bias,bias,-bias,bias,-bias);
            long reference = process(lut, tone);
            long[] times = new long[3];
            for (int i = 0; i < times.length; i++) {
                long start = System.nanoTime();
                if (process(lut, tone) != reference) throw new AssertionError("inconsistent output");
                times[i] = (System.nanoTime()-start) / 1000000;
            }
            Arrays.sort(times);
            System.out.println("bias=" + bias + " ms=" + Arrays.toString(times) + " checksum=" + reference);
        }
    }
}
