package com.enterprisebuddy.agent;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Env;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;
import com.enterprisebuddy.util.Web;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Post photos from Meta's Muse Image API. The ILMU models write all the text; Muse only draws. A picture takes about 25 seconds. */
public final class Muse {
    private Muse() {}

    public record Picture(byte[] data, String ext) {}

    public static boolean ready() {
        return !Env.get("MUSE_API_KEY").isEmpty();
    }

    /** One square picture. Temporary failures are retried until the time is up. */
    public static Picture draw(String prompt, int timeoutS) throws IOException {
        String json = Json.dumps(D.of("model", Env.get("MUSE_IMAGE_MODEL", "muse-image-1.0"), "prompt", prompt, "size", "1024x1024", "n", 1));
        long end = System.currentTimeMillis() + timeoutS * 1000L;
        for (int attempt = 1; ; attempt++) {
            String why;
            try {
                HttpResponse<String> r = send(json, end - System.currentTimeMillis());
                if (r.statusCode() == 200) return picture(r.body());
                why = "HTTP " + r.statusCode() + " " + Py.cut(r.body(), 200);
                if (r.statusCode() != 429 && r.statusCode() < 500) throw new Refused(why);
            } catch (Refused e) {
                throw e;
            } catch (IOException e) {
                why = Py.msg(e);
            }
            long wait = 2000L * attempt;
            if (attempt == 3 || System.currentTimeMillis() + wait >= end) throw new IOException(why);
            Py.sleep(wait / 1000.0);
        }
    }

    /** A request that would fail again: a wrong key, no credit or a refused prompt. */
    private static final class Refused extends IOException {
        Refused(String message) {
            super(message);
        }
    }

    private static HttpResponse<String> send(String json, long ms) throws IOException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(Env.get("MUSE_BASE_URL", "https://api.meta.ai/v1") + "/images/generations")).timeout(Duration.ofMillis(Math.max(1, ms)))
                .header("Authorization", "Bearer " + Env.get("MUSE_API_KEY")).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build();
        var f = Web.CLIENT.sendAsync(req, HttpResponse.BodyHandlers.ofString());
        try {
            return f.get(Math.max(1, ms), TimeUnit.MILLISECONDS);  // the request's own timeout does not cover the body
        } catch (TimeoutException e) {
            f.cancel(true);
            throw new IOException("the picture took too long");
        } catch (ExecutionException e) {
            throw new IOException(Py.msg(e.getCause()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Refused("interrupted");
        }
    }

    private static Picture picture(String body) throws IOException {
        try {
            byte[] b = Base64.getDecoder().decode(Json.obj(body).onlyDicts("data").get(0).s("b64_json"));
            if (b.length > 12 && b[0] == 'R' && b[8] == 'W') return new Picture(b, ".webp");
            if (b.length > 12 && b[0] == (byte) 0x89 && b[1] == 'P') return new Picture(b, ".png");
            if (b.length > 12 && b[0] == (byte) 0xFF && b[1] == (byte) 0xD8) return new Picture(b, ".jpg");
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            // reported below
        }
        throw new IOException("the answer had no picture in it");
    }
}
