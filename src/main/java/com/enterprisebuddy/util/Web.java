package com.enterprisebuddy.util;

import com.enterprisebuddy.arrays.Dict;
import com.enterprisebuddy.arrays.Pair;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Matcher;

/** Outgoing HTTP for public pages, with a guard against reaching the server's own network. */
public final class Web {
    private Web() {}

    public static final String BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36";
    public static final HttpClient CLIENT = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public record Page(int status, byte[] body, String url, String contentType) {
        public String text() {
            Matcher m = Py.find("(?i)charset=\"?([\\w-]+)", contentType);
            try {
                return new String(body, m == null ? StandardCharsets.UTF_8 : Charset.forName(m.group(1)));
            } catch (IllegalArgumentException e) {
                return new String(body, StandardCharsets.UTF_8);
            }
        }
    }

    /** Refuses anything but http(s) to a public address (no localhost, private network or cloud metadata server). */
    public static void requirePublic(URI u) throws IOException {
        String scheme = Py.s(u.getScheme()).toLowerCase();
        if (!scheme.equals("http") && !scheme.equals("https") || u.getHost() == null) throw new IOException("only public http(s) pages can be read");
        for (InetAddress a : InetAddress.getAllByName(u.getHost())) {
            byte[] b = a.getAddress();
            boolean carrierNat = b.length == 4 && (b[0] & 255) == 100 && (b[1] & 192) == 64, uniqueLocal = b.length == 16 && (b[0] & 254) == 252;
            if (a.isLoopbackAddress() || a.isAnyLocalAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isMulticastAddress() || carrierNat || uniqueLocal) {
                throw new IOException("that address is not a public web page");
            }
        }
    }

    /** GETs a public page (or POSTs a form), following up to 5 redirects, each checked again. Non-2xx throws. */
    public static Page fetch(String url, Dict<String, String> headers, String form, int timeoutS, int maxBytes) throws IOException {
        URI u;
        try {
            u = URI.create(url.trim().replace(" ", "%20"));
        } catch (IllegalArgumentException e) {
            throw new IOException("not a valid web address");
        }
        for (int hop = 0; hop < 6; hop++) {
            requirePublic(u);
            HttpRequest.Builder b = HttpRequest.newBuilder(u).timeout(Duration.ofSeconds(timeoutS));
            headers.forEach(b::header);
            if (form != null) b.header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form));
            HttpResponse<InputStream> r;
            try {
                r = CLIENT.send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            }
            try (InputStream in = r.body()) {
                String loc = r.headers().firstValue("location").orElse("");
                if (r.statusCode() / 100 == 3 && !loc.isEmpty()) {
                    try {
                        u = u.resolve(loc.replace(" ", "%20"));
                    } catch (IllegalArgumentException e) {
                        throw new IOException("bad redirect");
                    }
                    continue;
                }
                if (r.statusCode() / 100 != 2) throw new IOException("HTTP Error " + r.statusCode());
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                for (int n; out.size() < maxBytes && (n = in.read(buf, 0, Math.min(buf.length, maxBytes - out.size()))) > 0; ) out.write(buf, 0, n);
                return new Page(r.statusCode(), out.toByteArray(), u.toString(), r.headers().firstValue("content-type").orElse(""));
            }
        }
        throw new IOException("too many redirects");
    }

    public static Page get(String url, int timeoutS, int maxBytes) throws IOException {
        return fetch(url, Dict.map("User-Agent", BROWSER_UA, "Accept-Language", "en-MY,en;q=0.9"), null, timeoutS, maxBytes);
    }

    private static final Dict<String, String> ENTITIES = Dict.ofEntries(Pair.of("amp", "&"), Pair.of("lt", "<"), Pair.of("gt", ">"), Pair.of("quot", "\""),
            Pair.of("apos", "'"), Pair.of("nbsp", " "), Pair.of("ndash", "–"), Pair.of("mdash", "—"), Pair.of("rsquo", "’"), Pair.of("lsquo", "‘"),
            Pair.of("ldquo", "“"), Pair.of("rdquo", "”"), Pair.of("hellip", "…"), Pair.of("copy", "©"), Pair.of("reg", "®"), Pair.of("trade", "™"),
            Pair.of("bull", "•"), Pair.of("middot", "·"), Pair.of("times", "×"), Pair.of("deg", "°"), Pair.of("eacute", "é"));

    public static String unescape(String t) {
        return Py.re("&(#[xX]?[0-9a-fA-F]{1,7}|[a-zA-Z]+);").matcher(t).replaceAll(m -> {
            String e = m.group(1), out = ENTITIES.get(e);
            if (e.startsWith("#")) {
                try {
                    boolean hex = e.length() > 1 && (e.charAt(1) == 'x' || e.charAt(1) == 'X');
                    out = Character.toString(Integer.parseInt(e.substring(hex ? 2 : 1), hex ? 16 : 10));
                } catch (IllegalArgumentException x) {
                    out = null;
                }
            }
            return Matcher.quoteReplacement(out == null ? m.group() : out);
        });
    }

    /** The readable text of an HTML page on one line. */
    public static String visibleText(String page) {
        page = Py.sub("(?is)<(script|style|noscript)[^>]*>.*?</\\1>", " ", page);
        return Py.sub("[\\s\\u00a0]+", " ", unescape(Py.sub("<[^>]+>", " ", page)));
    }
}
