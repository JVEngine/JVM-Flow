package io.jflow.intent;

import io.jflow.ast.Stmt;
import io.jflow.diag.Diagnostic;
import io.jflow.util.Json;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Asks a large language model (any OpenAI-compatible chat-completions API) to
 * write the body of an intent.
 *
 * <p>The model only proposes: its answer is parsed and verified by the
 * {@link IntentEngine}, and if it is rejected the diagnostics are sent back so
 * the model can repair it. Accepted answers are stored in the lock file, so the
 * model is never consulted during a build.
 *
 * <p>Configuration (environment variables):
 * <ul>
 *   <li>{@code JFLOW_AI_URL} – base URL, e.g. {@code https://api.openai.com/v1}</li>
 *   <li>{@code JFLOW_AI_KEY} – API key (optional for local servers)</li>
 *   <li>{@code JFLOW_AI_MODEL} – model name (default {@code gpt-4o-mini})</li>
 * </ul>
 */
public final class LlmResolver implements IntentResolver {

    static final String SYSTEM_PROMPT = """
            You write code in JFlow, an English-like programming language.
            Reply with ONLY the statements that implement the intent, inside one ```jflow code block.
            Do not repeat the 'intent' line, do not write 'end' for the intent, do not use 'use', 'define' or 'intent'.
            JFlow cheat sheet:
              let total be 0            set total to total plus 1      increase total by 1
              say "Hello, {name}!"      say total                       ask "Your name?" into name
              if x is greater than 3 then say "big" otherwise say "small"
              if x is at least 3 ... otherwise if x is 0 ... otherwise ... end
              repeat 3 times ... end    while x is less than 10 ... end  for each item in items ... end
              count i from 1 to 10 by 2 ... end                         stop / skip
              let xs be [1, 2, 3]       add 4 to xs     item 1 of xs (positions start at 1)   length(xs)
              let person be {"name": "Ada"}   person.name
              operators: plus minus times "divided by" modulo "joined with", is, is not, and, or, not
              conditions: "x is even", "xs is empty", "xs contains 3", "x is at most 5"
              builtins: length sum max min average sorted reversed range(1, 5) split join uppercase lowercase
                        trim text number round floor ceiling abs sqrt power keys values first last type copy
              return value (only in named intents)   fail "message"
            A named intent behaves like a function: use 'return' to give back its result.
            An anonymous intent runs in place: use 'say' to show results.
            """;

    private static final Pattern FENCE = Pattern.compile("```[a-zA-Z]*\\s*\\n(.*?)```", Pattern.DOTALL);

    private final URI endpoint;
    private final String apiKey;
    private final String model;
    private final HttpClient http;

    public LlmResolver(String baseUrl, String apiKey, String model) {
        String url = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        if (!url.endsWith("/chat/completions")) {
            url = url + "/chat/completions";
        }
        this.endpoint = URI.create(url);
        this.apiKey = apiKey;
        this.model = model == null || model.isBlank() ? "gpt-4o-mini" : model;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
    }

    /** Builds a resolver from {@code JFLOW_AI_*} variables, or empty when not configured. */
    public static Optional<LlmResolver> fromEnvironment(Map<String, String> env) {
        String url = env.get("JFLOW_AI_URL");
        if (url == null || url.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new LlmResolver(url.trim(), env.get("JFLOW_AI_KEY"), env.get("JFLOW_AI_MODEL")));
    }

    @Override
    public String name() {
        return "ai:" + model;
    }

    @Override
    public boolean deterministic() {
        return false;
    }

    @Override
    public Optional<String> propose(ResolutionRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("temperature", 0L);
        List<Object> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", SYSTEM_PROMPT));
        messages.add(Map.of("role", "user", "content", userPrompt(request)));
        body.put("messages", messages);
        HttpRequest.Builder req = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(120))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.write(body)));
        if (apiKey != null && !apiKey.isBlank()) {
            req.header("Authorization", "Bearer " + apiKey);
        }
        try {
            HttpResponse<String> res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() / 100 != 2) {
                throw new IllegalStateException("AI service answered HTTP " + res.statusCode());
            }
            return Optional.ofNullable(extractCode(content(Json.parse(res.body()))));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot reach the AI service at " + endpoint + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for the AI service", e);
        }
    }

    static String userPrompt(ResolutionRequest request) {
        Stmt.Intent intent = request.intent();
        StringBuilder sb = new StringBuilder();
        sb.append("Goal: ").append(intent.goal()).append('\n');
        if (intent.name() != null) {
            sb.append("Named intent '").append(intent.name()).append("'");
            sb.append(intent.params().isEmpty() ? " with no inputs"
                    : " with inputs: " + String.join(", ", intent.params()));
            sb.append(". Use 'return' for the result.\n");
        } else {
            sb.append("Anonymous intent: it runs in place; show results with 'say'.\n");
        }
        for (Stmt.Contract c : intent.requires()) {
            sb.append("Guaranteed beforehand (require): ").append(c.text()).append('\n');
        }
        for (Stmt.Contract c : intent.ensures()) {
            sb.append("Must hold afterwards (ensure, 'result' is the returned value): ").append(c.text()).append('\n');
        }
        sb.append("Names you may use: ").append(String.join(", ", new TreeSet<>(request.knownNames()))).append('\n');
        if (request.isRepair()) {
            sb.append("\nYour previous answer was rejected by the compiler:\n```jflow\n")
                    .append(request.previousSource()).append("\n```\nProblems:\n");
            for (Diagnostic d : request.problems()) {
                sb.append("- ").append(d.code()).append(": ").append(d.message());
                if (d.hint() != null) {
                    sb.append(" (").append(d.hint()).append(')');
                }
                sb.append('\n');
            }
            sb.append("Reply with a corrected version.\n");
        }
        return sb.toString();
    }

    private static String content(Object response) {
        if (response instanceof Map<?, ?> m && m.get("choices") instanceof List<?> choices && !choices.isEmpty()
                && choices.get(0) instanceof Map<?, ?> choice && choice.get("message") instanceof Map<?, ?> msg
                && msg.get("content") instanceof String text) {
            return text;
        }
        throw new IllegalStateException("Unexpected answer from the AI service");
    }

    /** Takes the first fenced code block, or the whole answer when there is none. */
    static String extractCode(String answer) {
        Matcher m = FENCE.matcher(answer);
        String code = m.find() ? m.group(1) : answer;
        code = code.strip();
        return code.isEmpty() ? null : code;
    }
}
