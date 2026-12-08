package com.enterprisebuddy.agent;

import com.enterprisebuddy.arrays.Seq;
import com.enterprisebuddy.arrays.SortedDict;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Env;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The ILMU API (https://docs.ilmu.ai): OpenAI-style chat completions, always streamed because non-streamed answers are cut
 * off after about 110 seconds. The GLM models can search the web on the server side by themselves.
 */
public final class Ilmu {
    private Ilmu() {}

    public static final String MODEL = Env.get("ILMU_MODEL", "ilmu-glm-5.3");
    /** Short background jobs: auto-replies, captions, suggestions. */
    public static final String FAST_MODEL = Env.get("ILMU_FAST_MODEL", "ilmu-glm-5.3-flash");
    private static final String EFFORT = Env.get("ILMU_REASONING_EFFORT", "low");
    private static final int MAX_TOKENS = Env.num("ILMU_MAX_TOKENS", 32000);

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ilmu-timer");
        t.setDaemon(true);
        return t;
    });

    private static String key() {
        return Env.get("ILMU_API_KEY");
    }

    public static boolean ready() {
        return !key().isEmpty();
    }

    public static final String NOT_READY = "The ILMU API key is not set. Put ILMU_API_KEY=sk-... in the .env file (or the server's environment) and restart.";

    /** An answer that cannot be had; the message is written for the owner. */
    public static final class IlmuError extends RuntimeException {
        final boolean retry;
        final int waitS;

        IlmuError(String message, boolean retry, int waitS) {
            super(message);
            this.retry = retry;
            this.waitS = waitS;
        }
    }

    /** One job that can be stopped from another thread or by its time limit. */
    public static final class Job implements AutoCloseable {
        private final ScheduledFuture<?> timer;
        private volatile InputStream open;
        private volatile boolean ended, timedOut;

        public Job(int timeoutS) {
            timer = TIMER.schedule(() -> {
                timedOut = true;
                stop();
            }, timeoutS, TimeUnit.SECONDS);
        }

        public void stop() {
            ended = true;
            InputStream in = open;
            if (in != null) CompletableFuture.runAsync(() -> shut(in));
        }

        private static void shut(InputStream in) {
            try {
                in.close();
            } catch (IOException ignored) {
                // already closed
            }
        }

        public boolean stopped() {
            return ended;
        }

        public boolean timedOut() {
            return timedOut;
        }

        void check() {
            if (ended) throw new IlmuError(timedOut ? "The AI took too long to answer." : "Stopped.", false, 0);
        }

        @Override
        public void close() {
            timer.cancel(false);
        }
    }

    public record Answer(String text, Seq<D> toolCalls, String finish) {}

    /** One model answer. Temporary failures are retried; nothing is shown to the owner until an answer is complete. */
    public static Answer chat(String model, Seq<D> messages, Seq<D> tools, Job job) {
        return chat(model, messages, tools, false, job);
    }

    /** With jsonOnly the API itself makes sure the answer is one JSON object. */
    static Answer chat(String model, Seq<D> messages, Seq<D> tools, boolean jsonOnly, Job job) {
        if (!ready()) throw new IlmuError(NOT_READY, false, 0);
        D body = D.of("model", model, "messages", messages, "stream", true);
        if (model.contains("glm")) body.set("reasoning_effort", EFFORT, "max_tokens", MAX_TOKENS);
        if (!tools.isEmpty()) body.set("tools", tools, "tool_choice", "auto");
        if (jsonOnly) body.put("response_format", D.of("type", "json_object"));
        String json = Json.dumps(body);
        for (int attempt = 1; ; attempt++) {
            job.check();
            int wait;
            try {
                return once(json, job);
            } catch (IlmuError e) {
                job.check();
                if (!e.retry || attempt == 4) throw e;
                wait = e.waitS;
            } catch (IOException e) {
                job.check();
                if (attempt == 4) throw new IlmuError("The ILMU API could not be reached: " + Py.msg(e), false, 0);
                wait = 0;
            }
            for (int ms = Math.max(wait * 1000, 1000 << attempt); ms > 0; ms -= 250) {
                job.check();
                Py.sleep(0.25);
            }
        }
    }

    private static Answer once(String json, Job job) throws IOException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(Env.get("ILMU_BASE_URL", "https://api.ilmu.ai/v1") + "/chat/completions")).timeout(Duration.ofSeconds(120))
                .header("Authorization", "Bearer " + key()).header("Content-Type", "application/json").header("Accept", "text/event-stream").POST(HttpRequest.BodyPublishers.ofString(json)).build();
        CompletableFuture<HttpResponse<InputStream>> f = HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofInputStream());
        HttpResponse<InputStream> r = null;
        while (r == null) {
            try {
                r = f.get(300, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                if (!job.stopped()) continue;
                f.cancel(true);
                job.check();
            } catch (ExecutionException e) {
                throw e.getCause() instanceof IOException io ? io : new IOException(Py.msg(e.getCause()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            }
        }
        try (InputStream in = r.body()) {
            job.open = in;
            if (job.stopped()) job.check();
            if (r.statusCode() != 200) {
                String text = new String(in.readNBytes(20000), StandardCharsets.UTF_8);
                throw failure(r.statusCode(), detail(text), r.headers().firstValue("x-ilmu-error-code").orElse(""), (int) Py.num(r.headers().firstValue("retry-after").orElse(""), 0));
            }
            return read(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)));
        } finally {
            job.open = null;
        }
    }

    private static Answer read(BufferedReader in) throws IOException {
        StringBuilder text = new StringBuilder();
        SortedDict<Integer, D> calls = new SortedDict<>();
        SortedDict<Integer, StringBuilder> args = new SortedDict<>();
        String finish = "";
        boolean done = false;
        for (String line; !done && (line = in.readLine()) != null; ) {
            if (!line.startsWith("data:")) continue;
            String data = line.substring(5).trim();
            if (data.equals("[DONE]")) {
                done = true;
                continue;
            }
            D ev;
            try {
                ev = Json.obj(data);
            } catch (IllegalArgumentException e) {
                continue;  // a comment or keep-alive
            }
            if (ev.get("error") instanceof D err) throw failure(err.i("ilmu_status", 500), err.s("message"), err.s("code"), 0);
            for (D choice : ev.onlyDicts("choices")) {
                D delta = choice.d("delta");
                text.append(delta.s("content"));
                for (D t : delta.onlyDicts("tool_calls")) {
                    int i = t.i("index", 0);
                    D c = calls.computeIfAbsent(i, k -> D.of("id", "", "type", "function", "function", D.of("name", "", "arguments", "")));
                    if (t.b("id")) c.put("id", t.s("id"));
                    if (t.d("function").b("name")) c.d("function").put("name", t.d("function").s("name"));
                    args.computeIfAbsent(i, k -> new StringBuilder()).append(t.d("function").s("arguments"));
                }
                if (choice.b("finish_reason")) finish = choice.s("finish_reason");
            }
        }
        if (!done && finish.isEmpty()) throw new IOException("the answer was cut off");
        args.forEach((i, a) -> {
            D c = calls.get(i);
            c.d("function").put("arguments", a.toString());
            if (!c.b("id")) c.put("id", "call_" + Py.hex(8));
        });
        return new Answer(text.toString(), new Seq<>(calls.values()), finish);
    }

    private static String detail(String body) {
        try {
            D d = Json.obj(body);
            return d.get("error") instanceof D e ? e.s("message") : d.s("error", d.s("message"));
        } catch (IllegalArgumentException e) {
            return Py.cut(body, 200);
        }
    }

    private static IlmuError failure(int status, String detail, String code, int retryAfter) {
        String why = detail.isBlank() ? "" : " (" + Py.cut(detail, 300) + ")";
        return switch (status) {
            case 401, 403 -> new IlmuError("The ILMU API key was refused. Check ILMU_API_KEY." + why, false, 0);
            case 402 -> new IlmuError("The ILMU account has no balance left. Top it up in the ILMU console." + why, false, 0);
            case 429 -> code.contains("quota_exhausted") ? new IlmuError("The ILMU token quota is used up for now." + why, false, 0)
                    : new IlmuError("The ILMU API is busy (too many requests). Try again in a minute." + why, true, Math.min(Math.max(retryAfter, 3), 30));
            case 408, 500, 502, 503, 504, 529 -> new IlmuError("The ILMU API had a temporary problem. Try again." + why, true, Math.min(retryAfter, 30));
            default -> new IlmuError("The ILMU API refused the request: HTTP " + status + why, false, 0);
        };
    }
}
