package io.jflow.interop;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class GoModuleInteropTest {
    private record Result(int status, String output) {}

    private Result run(Path dir, Map<String, String> env, String... args) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(args).directory(dir.toFile()).redirectErrorStream(true);
        builder.environment().putAll(env);
        Process process = builder.start();
        CompletableFuture<String> output = CompletableFuture.supplyAsync(() -> {
            try {
                return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("Command timed out: " + String.join(" ", args));
        }
        return new Result(process.exitValue(), output.get(10, TimeUnit.SECONDS).replace("\r\n", "\n"));
    }

    private void publish(Path proxy, String version, String message) throws IOException {
        Path versions = proxy.resolve("example.com/greeting/@v");
        Files.createDirectories(versions);
        String mod = "module example.com/greeting\n\ngo 1.18\n";
        Files.writeString(versions.resolve(version + ".mod"), mod);
        Files.writeString(versions.resolve(version + ".info"),
                "{\"Version\":\"" + version + "\",\"Time\":\"2024-01-01T00:00:00Z\"}");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(versions.resolve(version + ".zip")))) {
            String prefix = "example.com/greeting@" + version + "/";
            zip.putNextEntry(new ZipEntry(prefix + "go.mod"));
            zip.write(mod.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry(prefix + "greeting.go"));
            zip.write(("package greeting\nfunc Hello() string { return \"" + message + "\" }\n")
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
    }

    private Result jflow(Path dir, Path module, Path cache, Path goCache, Path source) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java").toString();
        return run(dir, Map.of("JFLOW_GO_MODULE", module.toString(), "JFLOW_CACHE", cache.toString(),
                        "GOMODCACHE", goCache.toString(), "GOPROXY", "off",
                        "GONOPROXY", "example.com", "GOPRIVATE", "example.com"),
                java, "-cp", Path.of("target/classes").toAbsolutePath().toString(),
                "io.jflow.cli.Main", "run", source.toString(), "--allow-host-interop");
    }

    @Test
    void pinnedModulesRunOfflineAndRejectMissingOrChangedDependencies(@TempDir Path dir) throws Exception {
        String go = System.getenv().getOrDefault("JFLOW_GO", "go");
        try {
            assumeTrue(run(dir, Map.of(), go, "version").status() == 0, "go toolchain required");
        } catch (IOException e) {
            assumeTrue(false, "go toolchain required");
        }
        Path proxy = dir.resolve("proxy");
        publish(proxy, "v1.0.0", "version one");
        publish(proxy, "v1.1.0", "version two");
        Path project = dir.resolve("project");
        Path modCache = dir.resolve("gomodcache");
        Path jflowCache = dir.resolve("jflowcache");
        Files.createDirectories(project);
        Path goMod = project.resolve("go.mod");
        Files.writeString(goMod, "module example.com/project\n\ngo 1.18\n\nrequire example.com/greeting v1.0.0\n");
        Map<String, String> setup = Map.of("GOPROXY", proxy.toUri().toString(), "GOSUMDB", "off",
                "GOMODCACHE", modCache.toString(), "GOWORK", "off", "GOFLAGS", "-modcacherw", "GOTOOLCHAIN", "local");
        Result download = run(project, setup, go, "mod", "download", "all");
        assertEquals(0, download.status(), download.output());
        Path source = dir.resolve("app.jflow");
        Files.writeString(source, "use go \"example.com/greeting\"\nsay greeting.Hello()\n");
        Result first = jflow(dir, project, jflowCache, modCache, source);
        assertEquals(0, first.status(), first.output());
        assertEquals("version one\n", first.output());

        Result absent = jflow(dir, project, jflowCache, dir.resolve("empty-cache"), source);
        assertEquals(1, absent.status(), absent.output());
        assertTrue(absent.output().contains("module lookup disabled"), absent.output());

        Path goSum = project.resolve("go.sum");
        String original = Files.readString(goSum);
        Files.delete(goSum);
        Result noSum = jflow(dir, project, jflowCache, modCache, source);
        assertEquals(1, noSum.status(), noSum.output());
        assertTrue(noSum.output().contains("Cannot read go.mod and go.sum"), noSum.output());
        Files.writeString(goSum, original);
        Files.writeString(goSum, original.replaceAll("h1:[A-Za-z0-9+/=]+",
                "h1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="));
        Result mismatch = jflow(dir, project, jflowCache, modCache, source);
        assertEquals(1, mismatch.status(), mismatch.output());
        assertTrue(mismatch.output().contains("SECURITY ERROR") || mismatch.output().contains("checksum mismatch"),
                mismatch.output());

        Files.writeString(goSum, original);
        Path cachedSource = modCache.resolve("example.com/greeting@v1.0.0/greeting.go");
        String cachedContent = Files.readString(cachedSource);
        assertTrue(cachedSource.toFile().setWritable(true), "Could not make cached test fixture writable");
        try {
            Files.writeString(cachedSource, "package greeting\nfunc Hello() string { return \"tampered\" }\n");
            Result tampered = jflow(dir, project, jflowCache, modCache, source);
            assertEquals(1, tampered.status(), tampered.output());
            assertTrue(tampered.output().contains("modified"), tampered.output());
        } finally {
            Files.writeString(cachedSource, cachedContent);
        }
        Files.writeString(goMod, "module example.com/project\n\ngo 1.18\n\nrequire example.com/greeting v1.1.0\n");
        download = run(project, setup, go, "mod", "download", "all");
        assertEquals(0, download.status(), download.output());
        Result second = jflow(dir, project, jflowCache, modCache, source);
        assertEquals(0, second.status(), second.output());
        assertEquals("version two\n", second.output());

        Files.writeString(goMod, Files.readString(goMod) + "\nreplace example.com/greeting => ../local\n");
        Result replaced = jflow(dir, project, jflowCache, modCache, source);
        assertEquals(1, replaced.status(), replaced.output());
        assertTrue(replaced.output().contains("replace directives are not supported"), replaced.output());
    }
}
