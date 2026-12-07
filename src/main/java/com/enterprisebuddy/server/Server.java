package com.enterprisebuddy.server;

import com.enterprisebuddy.agent.Assistant;
import com.enterprisebuddy.agent.Ilmu;
import com.enterprisebuddy.agent.Run;
import com.enterprisebuddy.agent.Runs;
import com.enterprisebuddy.console.Automations;
import com.enterprisebuddy.console.Inbox;
import com.enterprisebuddy.console.Tasks;
import com.enterprisebuddy.console.Workspace;
import com.enterprisebuddy.shopee.ShopAgent;
import com.enterprisebuddy.shopee.Sim;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Env;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;

/** The web server: the console and demo pages, the /api routes, live run updates and the background jobs. */
public final class Server {
    private Server() {}

    private static final String PASSWORD = Env.get("ENTERPRISE_BUDDY_PASSWORD");
    /** One live-update connection lasts at most this long, because Firebase Hosting cuts requests after 60 s. The page reconnects by itself. */
    private static final int STREAM_S = Math.max(5, Math.min(Env.num("ENTERPRISE_BUDDY_STREAM_SECONDS", 40), 55));
    /** The app icon, also shown on the password page, so it is served without the password. */
    private static final D ICONS = D.of("/icon.png", "icon.png", "/icon-small.png", "icon-small.png", "/favicon.ico", "icon-small.png");
    private static final D PAGES = D.of("", "console", "login", "console", "shop", "shop", "whatsapp", "whatsapp", "shopee", "shopee", "linkedin", "linkedin", "instagram", "instagram");

    public static HttpServer start(String host, int port) throws IOException {
        HttpServer s = HttpServer.create(new InetSocketAddress(host, port), 100);
        s.setExecutor(Runs.POOL);
        s.createContext("/", Server::handle);
        s.start();
        return s;
    }

    // ------------------------------------------------------------ background jobs
    private static void every(String name, double firstS, double everyS, Runnable job) {
        Thread t = new Thread(() -> {
            Py.sleep(firstS);
            while (true) {
                try {
                    job.run();
                } catch (RuntimeException e) {  // keep the job alive
                    Runs.audit("action", name + "_error", "error", Py.msg(e));
                }
                Py.sleep(everyS);
            }
        }, name);
        t.setDaemon(true);
        t.start();
    }

    /** Loads saved work and starts everything that runs without a request. */
    public static void boot() {
        Sim.install(false);
        Tasks.recover();
        Runs.loadSaved();
        Automations.load();
        Views.ensureShopeeBusiness();
        Sim.start();
        every("automation", 30, 30, () -> {
            Automations.check(null);
            Automations.publishDue();
        });
        every("recruiting", 60, 60, Inbox::scan);
        every("shopee-agent", 8, 90, ShopAgent::runAll);
        every("winback", 3600, 3600, Views::winbacks);
        if (!Ilmu.ready()) return;
        every("auto-reply", 4, 4, Assistant::autoReplies);
        every("autopost", 60, 60, Assistant::autoposts);
        every("daily", 5, 600, () -> Workspace.businesses().forEach(b -> Assistant.daily(b.s("id"), false)));
    }

    // ------------------------------------------------------------ requests
    private static void handle(HttpExchange x) {
        try (x) {
            String path = x.getRequestURI().getPath(), method = x.getRequestMethod();
            try {
                if (method.equals("HEAD")) method = "GET";
                if (path.equals("/healthz") || path.equals("/api/health")) json(x, 200, D.of("ok", true, "ai", Ilmu.ready()));
                else if (method.equals("GET") && ICONS.containsKey(path)) bytes(x, 200, "image/png", Disk.bytes(Disk.path("web/console/" + ICONS.s(path))));
                else if (path.equals("/api/unlock") && method.equals("POST")) unlock(x);
                else if (!allowed(x)) locked(x, path);
                else if (method.equals("GET")) get(x, path);
                else if (method.equals("POST")) post(x, path);
                else json(x, 405, D.of("error", "method not allowed"));
            } catch (IllegalArgumentException e) {
                json(x, 400, D.of("error", Py.msg(e)));
            } catch (IllegalStateException e) {
                json(x, 409, D.of("error", Py.msg(e)));
            } catch (Ilmu.IlmuError e) {
                json(x, 502, D.of("error", Py.msg(e)));
            } catch (RuntimeException e) {
                System.err.println(method + " " + path + " failed");
                e.printStackTrace();
                json(x, 500, D.of("error", Py.msg(e)));
            }
        } catch (IOException e) {
            // the browser went away
        }
    }

    private static void get(HttpExchange x, String path) throws IOException {
        if (!path.startsWith("/api/")) {
            if (path.startsWith("/files/")) file(x, path.substring(7));
            else page(x, path);
            return;
        }
        D q = query(x.getRequestURI().getRawQuery());
        Matcher m = Routes.at("/api/stream/([\\w-]+)", path);
        if (m != null) {
            Run run = Runs.get(m.group(1));
            if (run == null) send(x, Routes.missingRun());
            else stream(x, run);
        } else if (shopee(path)) send(x, Routes.shopee("GET", path, q, new D()));
        else send(x, lookup(() -> Routes.get(path, q)));
    }

    private interface Work {
        Object run() throws IOException;
    }

    /** A failed map or web lookup is a bad gateway, not a broken browser connection. */
    private static Object lookup(Work w) {
        try {
            return w.run();
        } catch (IOException e) {
            return new Routes.Reply(D.of("error", Py.msg(e)), 502);
        }
    }

    private static void post(HttpExchange x, String path) throws IOException {
        int limit = path.equals("/api/media") ? 30_000_000 : 1_000_000;
        byte[] raw = x.getRequestBody().readNBytes(limit + 1);
        if (raw.length > limit) {
            json(x, 413, D.of("error", path.equals("/api/media") ? "The file is too big (max 20 MB)." : "The request is too big."));
            return;
        }
        Object body = raw.length == 0 ? new D() : Json.parse(new String(raw, StandardCharsets.UTF_8));
        send(x, shopee(path) ? Routes.shopee("POST", path, new D(), body instanceof D d ? d : new D()) : lookup(() -> Routes.post(path, body)));
    }

    private static boolean shopee(String path) {
        return path.startsWith("/api/shopee/") || path.startsWith("/api/shopee-agent/");
    }

    private static D query(String raw) {
        D q = new D();
        for (String p : raw == null ? new String[0] : raw.split("&")) {
            String[] kv = p.split("=", 2);
            if (kv.length == 2 && !kv[1].isEmpty()) q.putIfAbsent(decode(kv[0]), decode(kv[1]));
        }
        return q;
    }

    private static String decode(String t) {
        return java.net.URLDecoder.decode(t, StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------ answers
    private static void send(HttpExchange x, Object v) throws IOException {
        if (v instanceof Routes.Reply r) json(x, r.status(), r.body());
        else json(x, 200, v);
    }

    private static void json(HttpExchange x, int status, Object v) throws IOException {
        bytes(x, status, "application/json; charset=utf-8", Json.dumps(v).getBytes(StandardCharsets.UTF_8));
    }

    private static void bytes(HttpExchange x, int status, String type, byte[] body) throws IOException {
        var h = x.getResponseHeaders();
        h.set("Content-Type", type);
        h.set("Cache-Control", "private, no-store");  // never shared: the answers belong to the signed-in owner
        h.set("X-Content-Type-Options", "nosniff");
        boolean head = x.getRequestMethod().equals("HEAD");
        x.sendResponseHeaders(status, head || body.length == 0 ? -1 : body.length);
        if (!head && body.length > 0) x.getResponseBody().write(body);
    }

    private static void page(HttpExchange x, String path) throws IOException {
        String name = Py.sub("(^/|/?(index\\.html)?$|\\.html$)", "", path);
        if (!PAGES.containsKey(name)) json(x, 404, D.of("error", "not found"));
        else bytes(x, 200, "text/html; charset=utf-8", Disk.bytes(Disk.path("web/" + PAGES.s(name) + (name.equals("login") ? "/login.html" : "/index.html"))));
    }

    /** Output files, sample data, guides and the demo shop page; nothing else on the disk. */
    private static void file(HttpExchange x, String rel) throws IOException {
        for (String dir : List.of("data/output", "data/sample", "data/guides", "demo")) {
            if (!rel.startsWith(dir + "/") || rel.contains("\\") || List.of(rel.split("/")).contains("..")) continue;
            Path p = Disk.path(rel);
            if (!Files.isRegularFile(p) || !p.toRealPath().startsWith(Disk.path(dir).toRealPath())) continue;
            String ext = rel.substring(rel.lastIndexOf('.') + 1).toLowerCase(), type = switch (ext) {
                case "html" -> "text/html; charset=utf-8";
                case "css" -> "text/css; charset=utf-8";
                case "js" -> "application/javascript; charset=utf-8";
                case "json" -> "application/json; charset=utf-8";
                case "svg" -> "image/svg+xml; charset=utf-8";
                case "png", "webp", "gif" -> "image/" + ext;
                case "jpg", "jpeg" -> "image/jpeg";
                case "mp4", "webm" -> "video/" + ext;
                default -> "text/plain; charset=utf-8";
            };
            if (ext.equals("svg")) x.getResponseHeaders().set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; img-src data:; sandbox");
            bytes(x, 200, type, Files.readAllBytes(p));
            return;
        }
        json(x, 404, D.of("error", "not found"));
    }

    /** Live run updates (Server-Sent Events). */
    private static void stream(HttpExchange x, Run run) throws IOException {
        var h = x.getResponseHeaders();
        h.set("Content-Type", "text/event-stream; charset=utf-8");
        h.set("Cache-Control", "private, no-store, no-transform");
        h.set("X-Accel-Buffering", "no");
        x.sendResponseHeaders(200, 0);
        OutputStream out = x.getResponseBody();
        int i = (int) Py.num(x.getRequestHeaders().getFirst("Last-Event-ID"), -1) + 1;
        long end = System.currentTimeMillis() + STREAM_S * 1000L;
        for (int tick = 0; System.currentTimeMillis() < end; tick++) {
            boolean over = !run.live();  // read before the events, so the last ones are never missed
            List<D> events = run.events();
            StringBuilder b = new StringBuilder();
            for (; i < events.size(); i++) b.append("id: ").append(i).append("\ndata: ").append(Json.dumps(events.get(i))).append("\n\n");
            if (over) b.append("event: end\ndata: {}\n\n");
            else if (b.isEmpty() && tick % 15 == 0) b.append(": ping\n\n");
            if (!b.isEmpty()) {
                out.write(b.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            if (over) return;
            Py.sleep(0.3);
        }
        out.write("event: rotate\ndata: {}\n\n".getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    // ------------------------------------------------------------ password
    /** Firebase Hosting passes on only the cookie named __session. It holds a keyed hash, never the password. */
    private static String token() {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(PASSWORD.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Py.toHex(mac.doFinal("enterprise-buddy session".getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean same(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    /** With ENTERPRISE_BUDDY_PASSWORD set, everything needs the session cookie (browsers) or Basic auth (scripts). */
    private static boolean allowed(HttpExchange x) {
        var h = x.getRequestHeaders();
        if (PASSWORD.isEmpty()) {  // local use: other websites open in the same browser may not send changes
            String origin = h.getFirst("Origin"), host = h.getFirst("Host"), via = h.getFirst("X-Forwarded-Host");
            return x.getRequestMethod().equals("GET") || origin == null || origin.endsWith("//" + host) || via != null && origin.endsWith("//" + via);
        }
        for (String line : h.getOrDefault("Cookie", List.of())) {
            for (String c : line.split(";")) if (c.trim().startsWith("__session=") && same(c.trim().substring(10), token())) return true;
        }
        String auth = h.getFirst("Authorization");
        if (auth == null || !auth.startsWith("Basic ")) return false;
        try {
            String up = new String(Base64.getDecoder().decode(auth.substring(6).trim()), StandardCharsets.UTF_8);
            return check(up.substring(up.indexOf(':') + 1));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static final Object GUESS = new Object();

    /** Wrong passwords are answered one at a time, slowly, so they cannot be guessed in bulk. */
    private static boolean check(String password) {
        if (same(password, PASSWORD)) return true;
        synchronized (GUESS) {
            Py.sleep(0.7);
        }
        return false;
    }

    private static void unlock(HttpExchange x) throws IOException {
        D body = Json.obj(new String(x.getRequestBody().readNBytes(10_000), StandardCharsets.UTF_8));
        if (PASSWORD.isEmpty() || !check(body.s("password"))) {
            json(x, 401, D.of("error", "Wrong password."));
            return;
        }
        boolean https = "https".equals(x.getRequestHeaders().getFirst("X-Forwarded-Proto"));
        x.getResponseHeaders().set("Set-Cookie", "__session=" + token() + "; Path=/; HttpOnly; SameSite=Lax; Max-Age=1209600" + (https ? "; Secure" : ""));
        json(x, 200, D.of("ok", true));
    }

    private static void locked(HttpExchange x, String path) throws IOException {
        if (PASSWORD.isEmpty()) json(x, 403, D.of("error", "This request came from another website."));
        else if (path.startsWith("/api/") || path.startsWith("/files/")) json(x, 401, D.of("error", "Please enter the password again (reload the page)."));
        else bytes(x, 401, "text/html; charset=utf-8", Disk.bytes(Disk.path("web/console/unlock.html")));
    }
}
