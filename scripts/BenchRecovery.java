import com.frameguide.FrameGeometry;
import com.frameguide.PendingPhotos;
import com.frameguide.PhotoOutput;
import com.frameguide.Shot;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

/** Host file operations only. Inject a refused rename without filling the user's disk. */
class BenchRecovery {
    public static void main(String[] args) throws Exception {
        var folder = Files.createTempDirectory("frameguide-bench-");
        var queue = PendingPhotos.INSTANCE;
        var shot = new Shot(new FrameGeometry(), PhotoOutput.CROP, null, null);
        byte[] bytes = new byte[2 * 1024 * 1024];
        new Random(315).nextBytes(bytes);
        try {
            for (boolean refuse : new boolean[]{false,true}) {
                long[] runs = new long[30];
                for (int i = -3; i < runs.length; i++) {
                    var path = Files.write(folder.resolve("shot-test.jpg"),bytes);
                    File source = new File(path.toString()) {
                        @Override public boolean renameTo(File dest) {
                            return !refuse && super.renameTo(dest);
                        }
                    };
                    long start = System.nanoTime();
                    if (!queue.keep(folder.toFile(),source,shot,null))
                        throw new AssertionError("failed recovery, rename refused=" + refuse);
                    if (i >= 0) runs[i] = System.nanoTime() - start;
                    File held = queue.list(folder.toFile(),System.currentTimeMillis()).get(0);
                    if (Files.mismatch(held.toPath(), Files.write(folder.resolve("ref"),bytes)) != -1 ||
                            !shot.equals(queue.read(held))) throw new AssertionError("changed output");
                    queue.resolve(held, () -> kotlin.Unit.INSTANCE);
                }
                Arrays.sort(runs);
                System.out.printf(Locale.ROOT, "refused=%s n=%d median=%.3fms p95=%.3fms%n",
                    refuse,runs.length,runs[14]/1e6,runs[28]/1e6);
            }
        } finally {
            try (var paths = Files.walk(folder)) {
                for (var file : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
    }
}
