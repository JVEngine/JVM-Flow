package io.jflow.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class LauncherTest {
    record Reply(int status, String output) {}

    private Reply launch(Path root, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("sh", root.resolve("bin/jflow").toString()));
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().put("JFLOW_JAVA",
                Path.of(System.getProperty("java.home"), "bin", "java").toString());
        Process process = builder.start();
        var output = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("launcher timed out");
        }
        return new Reply(process.exitValue(), output.get(10, TimeUnit.SECONDS));
    }

    private Path installation(Path dir) throws Exception {
        assumeFalse(System.getProperty("os.name").toLowerCase().contains("win"),
                "POSIX launcher test");
        Path root = dir.resolve("installation with spaces");
        Files.createDirectories(root.resolve("bin"));
        Files.createDirectories(root.resolve("target"));
        Files.copy(Path.of("bin/jflow"), root.resolve("bin/jflow"));
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        Path classes = Path.of("target/classes");
        try (var jar = new JarOutputStream(Files.newOutputStream(root.resolve("target/jflow.jar")), manifest);
             var files = Files.walk(classes)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                jar.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, jar);
                jar.closeEntry();
            }
        }
        return root;
    }

    private Path library(Path dir, boolean module) throws Exception {
        Path source = dir.resolve(module ? "module-src" : "jar-src");
        Path classes = dir.resolve(module ? "module-classes" : "jar-classes");
        Files.createDirectories(source.resolve("device"));
        Files.createDirectories(classes);
        Path java = source.resolve("device/Driver.java");
        Files.writeString(java, """
                package device;
                public class Driver {
                    public static String firmware() { return "TinyGo"; }
                    public static String libraryPath() { return System.getProperty("java.library.path"); }
                    public static void loadFirmware() { System.loadLibrary("firmware"); }
                    public static native int readFirmware();
                }
                """);
        List<String> args = new ArrayList<>(List.of("--release", "17", "-d", classes.toString(), java.toString()));
        if (module) {
            Path descriptor = source.resolve("module-info.java");
            Files.writeString(descriptor, "module firmware.driver { exports device; }");
            args.add(descriptor.toString());
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new)));
        Path archive = dir.resolve(module ? "firmware-module.jar" : "firmware-driver.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(archive));
             var files = Files.walk(classes)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                jar.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, jar);
                jar.closeEntry();
            }
        }
        return archive;
    }

    @Test
    void externalJarAndNativeLibraryPathReachTheJvm(@TempDir Path dir) throws Exception {
        Path root = installation(dir);
        Path jar = library(dir, false);
        Path nativePath = dir.resolve("native libraries");
        Path program = dir.resolve("driver.jflow");
        Files.writeString(program, """
                use java "device.Driver"
                say Driver.firmware()
                say Driver.libraryPath()
                """);
        Reply reply = launch(root, "--allow-host-interop", "--class-path", jar.toString(),
                "--native-library-path", nativePath.toString(), "run", program.toString());
        assertEquals(0, reply.status(), reply.output());
        assertEquals("TinyGo\n" + nativePath + "\n", reply.output());
    }

    @Test
    void exportedJpmsModuleIsResolved(@TempDir Path dir) throws Exception {
        Path root = installation(dir);
        Path module = library(dir, true);
        Path program = dir.resolve("driver.jflow");
        Files.writeString(program, "use java \"device.Driver\"\nsay Driver.firmware()\n");
        Reply reply = launch(root, "--allow-host-interop", "--module-path", module.toString(),
                "--add-modules", "firmware.driver", "run", program.toString());
        assertEquals(0, reply.status(), reply.output());
        assertEquals("TinyGo\n", reply.output());
        Reply automatic = launch(root, "--allow-host-interop", "--module-path", module.toString(),
                "run", program.toString());
        assertEquals(0, automatic.status(), automatic.output());
    }

    @Test
    void jniLibraryCanBeCalledThroughAJavaWrapper(@TempDir Path dir) throws Exception {
        assumeTrue(System.getProperty("os.name").toLowerCase().contains("linux"), "Linux JNI fixture");
        assumeTrue(Files.isExecutable(Path.of("/usr/bin/cc")), "C compiler required");
        Path root = installation(dir);
        Path jar = library(dir, false);
        Path nativeDir = dir.resolve("native libraries");
        Files.createDirectories(nativeDir);
        Path source = dir.resolve("firmware.c");
        Files.writeString(source, """
                #include <jni.h>
                JNIEXPORT jint JNICALL Java_device_Driver_readFirmware(JNIEnv *env, jclass type) {
                    return 42;
                }
                """);
        Path headers = Path.of(System.getProperty("java.home"), "include");
        Process compiler = new ProcessBuilder("/usr/bin/cc", "-shared", "-fPIC",
                "-I" + headers, "-I" + headers.resolve("linux"), source.toString(),
                "-o", nativeDir.resolve("libfirmware.so").toString()).redirectErrorStream(true).start();
        String errors = new String(compiler.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, compiler.waitFor(), errors);
        Path program = dir.resolve("firmware.jflow");
        Files.writeString(program, """
                use java "device.Driver"
                Driver.loadFirmware()
                say Driver.readFirmware()
                """);
        Reply reply = launch(root, "--allow-host-interop", "--class-path", jar.toString(),
                "--native-library-path", nativeDir.toString(), "--enable-native-access", "ALL-UNNAMED",
                "run", program.toString());
        assertEquals(0, reply.status(), reply.output());
        assertEquals("42\n", reply.output());
    }

    @Test
    void invalidOrUnapprovedStartupOptionsFailExplicitly(@TempDir Path dir) throws Exception {
        Path root = installation(dir);
        Reply denied = launch(root, "--class-path", "driver.jar", "version");
        assertEquals(2, denied.status());
        assertTrue(denied.output().contains("requires --allow-host-interop"));
        assertEquals(2, launch(root, "--module-path").status());
        Reply nativePaths = launch(root, "--native", "--allow-host-interop",
                "--class-path", "driver.jar", "version");
        assertEquals(2, nativePaths.status());
        assertTrue(nativePaths.output().contains("at image build time"));
        Reply missing = launch(root, "--native", "version");
        assertEquals(2, missing.status());
        assertTrue(missing.output().contains("native executable not found"));
    }

    @Test
    void nativeModeForwardsOnlyProgramArguments(@TempDir Path dir) throws Exception {
        Path root = installation(dir);
        Path executable = root.resolve("target/jflow-native");
        Files.writeString(executable, "#!/usr/bin/env sh\nprintf '%s\\n' \"$@\"\n");
        assertTrue(executable.toFile().setExecutable(true));
        Reply reply = launch(root, "--native", "--allow-host-interop", "run", "firmware.jflow");
        assertEquals(0, reply.status(), reply.output());
        assertEquals("run\nfirmware.jflow\n--allow-host-interop\n", reply.output());
    }
}
