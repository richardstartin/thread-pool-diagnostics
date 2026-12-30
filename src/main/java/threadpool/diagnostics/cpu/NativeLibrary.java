package threadpool.diagnostics.cpu;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;

import threadpool.diagnostics.agent.Config;

/** Extracts and loads the libtpd.so matching this platform from the agent jar. */
final class NativeLibrary {

    private NativeLibrary() {}

    /** Returns null on success, otherwise why the library was not loaded. */
    static String load(Config cfg, String agentJar) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (!os.contains("linux")) {
            return "unsupported OS " + System.getProperty("os.name");
        }
        try {
            if (cfg.nativeLibrary != null) {
                System.load(Paths.get(cfg.nativeLibrary).toAbsolutePath().toString());
                return null;
            }
            String arch = arch();
            if (arch == null) {
                return "unsupported architecture " + System.getProperty("os.arch");
            }
            String target = "linux-" + arch + "-" + libc();
            String entry = "native/" + target + "/libtpd.so";
            try (JarFile jar = new JarFile(agentJar)) {
                ZipEntry ze = jar.getEntry(entry);
                if (ze == null) {
                    return "agent jar has no " + entry;
                }
                Path tmp = Files.createTempFile("libtpd-", ".so");
                try (InputStream in = jar.getInputStream(ze)) {
                    Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
                }
                try {
                    System.load(tmp.toAbsolutePath().toString());
                } finally {
                    // the mapping survives deletion
                    Files.deleteIfExists(tmp);
                }
            }
            return null;
        } catch (Throwable t) {
            return "failed to load: " + t;
        }
    }

    static String arch() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        switch (arch) {
            case "amd64":
            case "x86_64":
                return "x86_64";
            case "aarch64":
            case "arm64":
                return "aarch64";
            default:
                return null;
        }
    }

    /** Detects musl by looking for its dynamic linker among this process's mappings. */
    static String libc() {
        try (BufferedReader reader = Files.newBufferedReader(Paths.get("/proc/self/maps"), StandardCharsets.ISO_8859_1)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.contains("ld-musl-") || line.contains("libc.musl-")) {
                    return "musl";
                }
            }
        } catch (IOException ignored) {
            // fall through
        }
        return "glibc";
    }
}
