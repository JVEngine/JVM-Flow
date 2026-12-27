package io.jflow.interop;

import io.jflow.runtime.Interpreter;
import io.jflow.runtime.JFlowCallable;
import io.jflow.runtime.RuntimeError;
import io.jflow.util.Json;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * Imports a Go package: {@code use go "strings"} then {@code strings.ToUpper("hi")}.
 *
 * <p>For each {@code package.Member} the bridge generates a tiny Go program that
 * calls the member through {@code reflect}, builds it with the local Go
 * toolchain, and exchanges arguments and results as JSON over stdin/stdout.
 * External packages require a selected Go project with pinned go.mod/go.sum
 * files and dependencies already present in the module cache. Builds never
 * download modules. Set {@code JFLOW_GO} to choose the Go executable and
 * {@code JFLOW_GO_MODULE} to select the project directory.
 */
public final class GoBridge implements ForeignBridge {

    private static final Pattern PACKAGE_PATH = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._~/-]*");
    private static final Pattern EXPORTED = Pattern.compile("[A-Z][A-Za-z0-9_]*");
    private static final long TIMEOUT_SECONDS = 300;
    private static final String SHIM_VERSION = "2";

    private final Map<String, Path> binaries = new ConcurrentHashMap<>();
    private final Path moduleDirectory;

    public GoBridge() {
        this(moduleDirectoryFromEnvironment());
    }

    /** Enables external packages using the pinned dependencies of a Go project. */
    public GoBridge(Path moduleDirectory) {
        this.moduleDirectory = moduleDirectory;
    }

    private static Path moduleDirectoryFromEnvironment() {
        String path = System.getenv("JFLOW_GO_MODULE");
        return path == null || path.isBlank() ? null : Path.of(path);
    }

    @Override
    public String language() {
        return "go";
    }

    @Override
    public String defaultAlias(String path) {
        String p = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        String last = p.substring(p.lastIndexOf('/') + 1);
        // Go convention: "gopkg.in/yaml.v3" is package yaml, "example.com/foo/v2" is foo.
        if (last.matches("v\\d+") && p.lastIndexOf('/') > 0) {
            String before = p.substring(0, p.lastIndexOf('/'));
            last = before.substring(before.lastIndexOf('/') + 1);
        }
        int dot = last.indexOf('.');
        if (dot > 0) {
            last = last.substring(0, dot);
        }
        return last.replace('-', '_');
    }

    @Override
    public ForeignRef load(String path) {
        if (!PACKAGE_PATH.matcher(path).matches() || path.contains("..")) {
            throw new RuntimeError("'" + path + "' is not a valid Go package path");
        }
        String first = path.substring(0, path.indexOf('/') < 0 ? path.length() : path.indexOf('/'));
        if (first.contains(".") && moduleDirectory == null) {
            throw new RuntimeError("Go module dependencies are not pinned; set JFLOW_GO_MODULE "
                    + "to a project with go.mod and go.sum");
        }
        return new PackageRef(path);
    }

    /** A handle to a Go package. */
    final class PackageRef implements ForeignRef {
        private final String path;

        PackageRef(String path) {
            this.path = path;
        }

        @Override
        public String displayName() {
            return "Go package " + path;
        }

        @Override
        public Object member(String name) {
            Map<?, ?> reply = run(path, name, "get", List.of());
            if ("func".equals(reply.get("kind"))) {
                return new FunctionRef(this, name);
            }
            return single(reply);
        }

        @Override
        public Object invoke(String name, List<Object> args) {
            return single(run(path, name, "call", args));
        }

        @Override
        public String toString() {
            return path;
        }
    }

    /** A Go function used as a value. */
    record FunctionRef(PackageRef pkg, String function) implements JFlowCallable {
        @Override
        public String name() {
            return pkg.path + "." + function;
        }

        @Override
        public int arity() {
            return -1;
        }

        @Override
        public Object call(Interpreter interpreter, List<Object> args) {
            return pkg.invoke(function, args);
        }
    }

    private static Object single(Map<?, ?> reply) {
        Object results = reply.get("results");
        if (!(results instanceof List<?> list) || list.isEmpty()) {
            return null;
        }
        if (list.size() == 1) {
            return list.get(0);
        }
        return new ArrayList<Object>(list);
    }

    private Map<?, ?> run(String pkg, String member, String mode, List<Object> args) {
        if (!EXPORTED.matcher(member).matches()) {
            throw new RuntimeError("Go member '" + member + "' is not exported (it must start with a capital letter)");
        }
        Path binary = binaries.computeIfAbsent(pkg + "." + member, k -> build(pkg, member));
        try {
            Process p = new ProcessBuilder(binary.toString(), mode)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            CompletableFuture<String> stdout = drain(p);
            try (OutputStream in = p.getOutputStream()) {
                in.write(Json.write(args).getBytes(StandardCharsets.UTF_8));
            }
            String out = await(p, stdout, "Go call " + pkg + "." + member).strip();
            Object parsed = Json.parse(out);
            if (!(parsed instanceof Map<?, ?> reply)) {
                throw new RuntimeError("Go call " + pkg + "." + member + " returned an invalid reply");
            }
            if (!Boolean.TRUE.equals(reply.get("ok"))) {
                throw new RuntimeError("Go " + pkg + "." + member + " failed: " + reply.get("error"));
            }
            return reply;
        } catch (IOException e) {
            throw new RuntimeError("Could not run Go call " + pkg + "." + member + ": " + e.getMessage(), e);
        } catch (IllegalArgumentException e) {
            throw new RuntimeError("Go call " + pkg + "." + member + " returned malformed JSON", e);
        }
    }

    private static String goCommand() {
        String env = System.getenv("JFLOW_GO");
        return env != null && !env.isBlank() ? env : "go";
    }

    private Path build(String pkg, String member) {
        Path tmp = null;
        try {
            Path root = cacheRoot();
            String goVersion = exec(root, goCommand(), "version").strip();
            String goEnvironment = exec(root, goCommand(), "env", "-json");
            boolean external = pkg.substring(0, pkg.indexOf('/') < 0 ? pkg.length() : pkg.indexOf('/')).contains(".");
            String moduleContent = "";
            String sumContent = "";
            if (external) {
                try {
                    moduleContent = Files.readString(moduleDirectory.resolve("go.mod"), StandardCharsets.UTF_8);
                    sumContent = Files.readString(moduleDirectory.resolve("go.sum"), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new RuntimeError("Cannot read go.mod and go.sum from " + moduleDirectory + ": "
                            + e.getMessage(), e);
                }
            }
            Path dir = root.resolve(hash(SHIM_VERSION + ":" + goVersion + ":" + goEnvironment + ":" + pkg + "." + member
                    + "\n" + moduleContent + "\n" + sumContent));
            Path binary = dir.resolve(isWindows() ? "call.exe" : "call");
            if (!external && Files.isExecutable(binary)) {
                return binary;
            }
            tmp = Files.createTempDirectory(root, "build-");
            Files.writeString(tmp.resolve("go.mod"), external ? moduleContent : "module jflowcall\n\ngo 1.18\n");
            if (external) {
                Files.writeString(tmp.resolve("go.sum"), sumContent);
                Object metadata = Json.parse(exec(tmp, goCommand(), "mod", "edit", "-json"));
                if (!(metadata instanceof Map<?, ?> mod)) {
                    throw new RuntimeError("Could not inspect the selected Go module");
                }
                if (mod.get("Replace") instanceof List<?> replacements && !replacements.isEmpty()) {
                    throw new RuntimeError("Go module replace directives are not supported; use pinned dependencies");
                }
                exec(tmp, goCommand(), "mod", "verify");
                exec(tmp, goCommand(), "list", "-mod=readonly", "-deps", pkg);
                if (Files.isExecutable(binary)) {
                    return binary;
                }
            }
            Files.writeString(tmp.resolve("main.go"), program(pkg, member));
            Path built = tmp.resolve(binary.getFileName());
            exec(tmp, goCommand(), "build", "-mod=readonly", "-o", built.toString(), ".");
            Files.createDirectories(dir);
            try {
                Files.move(built, binary, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(built, binary, StandardCopyOption.REPLACE_EXISTING);
            }
            return binary;
        } catch (IOException e) {
            throw new RuntimeError("The Go toolchain is required for 'use go' (" + e.getMessage()
                    + "). Install Go or set JFLOW_GO.", e);
        } finally {
            deleteQuietly(tmp);
        }
    }

    /**
     * Per-user cache for compiled shims: {@code $JFLOW_CACHE}, else
     * {@code $XDG_CACHE_HOME/jflow/go}, else {@code ~/.cache/jflow/go}. It is
     * created private (0700) and must be owned by the current user, so no other
     * account can plant a binary that JFlow would then execute.
     */
    static Path cacheRoot() throws IOException {
        String custom = System.getenv("JFLOW_CACHE");
        String xdg = System.getenv("XDG_CACHE_HOME");
        Path home = Path.of(System.getProperty("user.home"));
        Path root = custom != null && !custom.isBlank() ? Path.of(custom).resolve("go")
                : xdg != null && !xdg.isBlank() ? Path.of(xdg, "jflow", "go")
                : home.resolve(".cache").resolve("jflow").resolve("go");
        Files.createDirectories(root);
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwx------"));
            UserPrincipal me = Files.getOwner(home);
            if (!Files.getOwner(root).equals(me)) {
                throw new IOException("the cache directory " + root + " is not owned by the current user");
            }
        }
        return root;
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
        } catch (IOException | UncheckedIOException ignored) {
            // best effort cleanup of the scratch directory
        }
    }

    private static CompletableFuture<String> drain(Process p) {
        return CompletableFuture.supplyAsync(() -> {
            try (InputStream in = p.getInputStream()) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /** Waits for the process with a timeout (output is drained concurrently, so this cannot block). */
    private static String await(Process p, CompletableFuture<String> output, String what) throws IOException {
        try {
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new RuntimeError(what + " timed out after " + TIMEOUT_SECONDS + " seconds");
            }
            return output.get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroyForcibly();
            throw new RuntimeError(what + " was interrupted", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IOException("could not read the output of " + what, e);
        }
    }

    private static String exec(Path dir, String... cmd) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true);
        builder.environment().put("GOPROXY", "off");
        builder.environment().put("GONOPROXY", "none");
        builder.environment().put("GOPRIVATE", "");
        builder.environment().put("GOSUMDB", "off");
        builder.environment().put("GOVCS", "*:off");
        builder.environment().put("GOTOOLCHAIN", "local");
        builder.environment().put("GOWORK", "off");
        builder.environment().put("GOFLAGS", "");
        builder.environment().put("GOENV", "off");
        Process p = builder.start();
        p.getOutputStream().close();
        String out = await(p, drain(p), "'" + String.join(" ", cmd) + "'");
        if (p.exitValue() != 0) {
            throw new RuntimeError("Could not compile the Go bridge (" + String.join(" ", cmd) + "):\n" + out.strip());
        }
        return out;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private static String hash(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String program(String pkg, String member) {
        return """
                package main

                import (
                	"encoding/json"
                	"fmt"
                	"os"
                	"reflect"

                	target "%s"
                )

                type response struct {
                	Ok      bool          `json:"ok"`
                	Kind    string        `json:"kind,omitempty"`
                	Results []interface{} `json:"results"`
                	Error   string        `json:"error,omitempty"`
                }

                func reply(r response) {
                	out, err := json.Marshal(r)
                	if err != nil {
                		out, _ = json.Marshal(response{Error: "cannot encode result: " + err.Error()})
                	}
                	fmt.Println(string(out))
                }

                func main() {
                	defer func() {
                		if p := recover(); p != nil {
                			reply(response{Error: fmt.Sprint(p)})
                		}
                	}()
                	value := reflect.ValueOf(target.%s)
                	mode := "call"
                	if len(os.Args) > 1 {
                		mode = os.Args[1]
                	}
                	if value.Kind() != reflect.Func {
                		reply(response{Ok: true, Kind: "value", Results: []interface{}{value.Interface()}})
                		return
                	}
                	if mode == "get" {
                		reply(response{Ok: true, Kind: "func"})
                		return
                	}
                	var raw []json.RawMessage
                	if err := json.NewDecoder(os.Stdin).Decode(&raw); err != nil {
                		reply(response{Error: "invalid arguments: " + err.Error()})
                		return
                	}
                	t := value.Type()
                	if (!t.IsVariadic() && len(raw) != t.NumIn()) || (t.IsVariadic() && len(raw) < t.NumIn()-1) {
                		reply(response{Error: fmt.Sprintf("expects %%d argument(s) but got %%d", t.NumIn(), len(raw))})
                		return
                	}
                	in := make([]reflect.Value, len(raw))
                	for i, r := range raw {
                		var pt reflect.Type
                		if t.IsVariadic() && i >= t.NumIn()-1 {
                			pt = t.In(t.NumIn() - 1).Elem()
                		} else {
                			pt = t.In(i)
                		}
                		p := reflect.New(pt)
                		if err := json.Unmarshal(r, p.Interface()); err != nil {
                			reply(response{Error: fmt.Sprintf("argument %%d: %%v", i+1, err)})
                			return
                		}
                		in[i] = p.Elem()
                	}
                	errorType := reflect.TypeOf((*error)(nil)).Elem()
                	results := []interface{}{}
                	for _, o := range value.Call(in) {
                		if o.Type() == errorType {
                			if !o.IsNil() {
                				reply(response{Error: o.Interface().(error).Error()})
                				return
                			}
                			continue
                		}
                		results = append(results, o.Interface())
                	}
                	reply(response{Ok: true, Results: results})
                }
                """.formatted(pkg, member);
    }
}
