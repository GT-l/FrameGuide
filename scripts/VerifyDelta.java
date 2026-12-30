import java.io.File;
import java.nio.file.Files;
import com.frameguide.core.update.DeltaUpdates;

/** Exercise the actual Kotlin reader with a signed target APK on a host JVM. */
class VerifyDelta {
    public static void main(String[] args) throws Exception {
        File base = new File(args[0]), patch = new File(args[1]), target = new File(args[2]);
        var dir = Files.createTempDirectory("fg-verify-");
        File result = dir.resolve("reconstructed.apk").toFile();
        try {
            DeltaUpdates.INSTANCE.reconstruct(base, patch, result, target.length(), "sha256:" + args[3]);
            if (Files.mismatch(result.toPath(), target.toPath()) != -1) throw new AssertionError("Mismatch");
            System.out.println("Kotlin reconstructed " + result.length() + " bytes, identical");
        } finally {
            Files.deleteIfExists(result.toPath());
            Files.delete(dir);
        }
    }
}
