package com.enterprisebuddy.server;

import com.enterprisebuddy.agent.Assistant;
import com.enterprisebuddy.agent.Ilmu;
import com.enterprisebuddy.agent.Run;
import com.enterprisebuddy.agent.Runs;
import com.enterprisebuddy.console.Automations;
import com.enterprisebuddy.console.Inbox;
import com.enterprisebuddy.console.Workspace;
import com.enterprisebuddy.shopee.ShopAgent;
import com.enterprisebuddy.shopee.Sim;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Env;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;
import com.enterprisebuddy.util.Space;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;

/** The web server: the console and demo pages, the /api routes, live run updates and the background jobs. */
public final class Server {
    private Server() {}

    /** One live-update connection lasts at most this long, because Firebase Hosting cuts requests after 60 s. The page reconnects by itself. */
    private static final int STREAM_S = Math.max(5, Math.min(Env.num("ENTERPRISE_BUDDY_STREAM_SECONDS", 40), 55));
    /** The app icon, also shown on the login page, so it is served without signing in. */
    private static final D ICONS = D.of("/icon.png", "icon.png", "/icon-small.png", "icon-small.png", "/favicon.ico", "icon-small.png");
    private static final D PAGES = D.of("", "console", "shop", "shop", "whatsapp", "whatsapp", "shopee", "shopee", "linkedin", "linkedin", "instagram", "instagram");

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
                    System.err.println(name + " failed: " + Py.msg(e));
                }
                Py.sleep(everyS);
            }
        }, name);
        t.setDaemon(true);
        t.start();
    }

    private static final Set<String> WORKING = ConcurrentHashMap.newKeySet();

    /** A job for each person using the app (see Spaces.active). One person's slow job does not hold up the others. */
    private static void each(String name, double firstS, double everyS, int minutes, Runnable job) {
        every(name, firstS, everyS, () -> Spaces.active(minutes).forEach(s -> {
            if (!WORKING.add(s.id + name)) return;
            Runs.POOL.execute(() -> {
                try {
                    if (!s.closed) s.run(job);
                } catch (RuntimeException e) {
                    if (!s.closed) System.err.println(name + " failed: " + Py.msg(e));
                } finally {
                    WORKING.remove(s.id + name);
                }
            });
        }));
    }

    /** Prepares the accounts and starts everything that runs without a request. dataDir: the mounted bucket, or "". */
    public static void boot(boolean cloud, String dataDir) throws IOException {
        Path keep = !dataDir.isEmpty() ? Path.of(dataDir) : cloud ? null : Disk.ROOT.resolve(".accounts");
        Space.requireUser();
        Spaces.init(keep, !dataDir.isEmpty());
        if (keep != null) Login.keepKey(keep);
        Thread open = new Thread(Spaces::openRecent, "open-accounts");
        open.setDaemon(true);
        open.start();
        every("old-guests", 60, 60, Spaces::dropOldGuests);
        if (!dataDir.isEmpty()) {
            every("save", 3, 3, () -> Spaces.save(false));
            every("save-database", 300, 300, () -> Spaces.save(true));
            Runtime.getRuntime().addShutdownHook(new Thread(() -> Spaces.save(true)));
        }
        each("shopee-sim", 2, 2, 5, Sim::tick);
        each("automation", 30, 30, 0, () -> {
            Automations.check(null);
            Automations.publishDue();
        });
        each("recruiting", 60, 60, 60, Inbox::scan);
        each("shopee-agent", 8, 90, 5, () -> {
            if (Space.now().demo) ShopAgent.runAll();
        });
        each("winback", 3600, 3600, 0, Views::winbacks);
        if (!Ilmu.ready()) return;
        each("auto-reply", 4, 4, 0, Assistant::autoReplies);
        each("autopost", 60, 60, 0, Assistant::autoposts);
        each("daily", 5, 600, 60, () -> Workspace.businesses().forEach(b -> Assistant.daily(b.s("id"), false)));
    }

    // ------------------------------------------------------------ requests
    private static void handle(HttpExchange x) {
        try (x) {
            String path = x.getRequestURI().getPath(), method = x.getRequestMethod();
            try {
                if (method.equals("HEAD")) method = "GET";
                if (path.equals("/healthz") || path.equals("/api/health")) json(x, 200, D.of("ok", true, "ai", Ilmu.ready()));
                else if (method.equals("GET") && ICONS.containsKey(path)) bytes(x, 200, "image/png", Disk.bytes(Disk.path("web/console/" + ICONS.s(path))));
                else if (!method.equals("GET") && !method.equals("POST")) json(x, 405, D.of("error", "method not allowed"));
                else if (method.equals("POST") && !sameSite(x)) json(x, 403, D.of("error", "This request came from another website."));
                else {
                    String who = Login.who(x.getRequestHeaders().getOrDefault("Cookie", List.of()));
                    Space user = who == null ? null : Spaces.find(who);
                    if (!login(x, method, path, user)) inside(user, method.equals("GET") ? () -> get(x, path) : () -> post(x, path));
                }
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

    /** The console page starts with who is signed in. */
    private static byte[] console() {
        D me = Views.pick(Spaces.me(), "name", "email", "guest", "tour_done");
        return Disk.text(Disk.path("web/console/index.html")).replace("\"__ME__\"", Json.dumps(me).replace("<", "\\u003c")).getBytes(StandardCharsets.UTF_8);
    }

    private static void page(HttpExchange x, String path) throws IOException {
        String name = Py.sub("(^/|/?(index\\.html)?$|\\.html$)", "", path);
        if (!PAGES.containsKey(name)) json(x, 404, D.of("error", "not found"));
        else bytes(x, 200, "text/html; charset=utf-8", name.isEmpty() ? console() : Disk.bytes(Disk.path("web/" + PAGES.s(name) + "/index.html")));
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

    // ------------------------------------------------------------ sign-in
    private interface Answer {
        void send() throws IOException;
    }

    private static void inside(Space user, Answer a) throws IOException {
        IOException[] failed = new IOException[1];
        user.run(() -> {
            try {
                a.send();
            } catch (IOException e) {
                failed[0] = e;
            }
        });
        if (failed[0] != null) throw failed[0];
    }

    /** Other websites open in the same browser may not send changes. */
    private static boolean sameSite(HttpExchange x) {
        var h = x.getRequestHeaders();
        String origin = h.getFirst("Origin"), host = h.getFirst("Host"), via = h.getFirst("X-Forwarded-Host");
        return origin == null || origin.endsWith("//" + host) || via != null && origin.endsWith("//" + via);
    }

    private static void redirect(HttpExchange x, String to) throws IOException {
        x.getResponseHeaders().set("Location", to);
        bytes(x, 302, "text/plain", new byte[0]);
    }

    /** Signing in and out, and sending everybody else to the login page. False when a signed-in user asked for something else. */
    private static boolean login(HttpExchange x, String method, String path, Space user) throws IOException {
        boolean post = method.equals("POST"), https = "https".equals(x.getRequestHeaders().getFirst("X-Forwarded-Proto"));
        if (path.equals("/login") || path.equals("/login/")) {
            if (user != null) redirect(x, "/");
            else bytes(x, 200, "text/html; charset=utf-8", Disk.bytes(Disk.path("web/console/login.html")));
        } else if (path.equals("/api/login") && !post) json(x, 200, Login.config());
        else if (post && List.of("/api/login", "/api/login/guest", "/api/logout").contains(path)) {
            Space now = switch (path) {
                case "/api/login" -> Login.google(Json.obj(new String(x.getRequestBody().readNBytes(20_000), StandardCharsets.UTF_8)).s("token"));
                case "/api/login/guest" -> Spaces.guest();
                default -> null;
            };
            if (user != null && user != now) Spaces.close(user);
            x.getResponseHeaders().set("Set-Cookie", Login.cookie(now, https));
            json(x, 200, D.of("ok", true));
        } else if (user == null) {
            if (path.startsWith("/api/") || path.startsWith("/files/")) json(x, 401, D.of("error", "Please sign in again."));
            else redirect(x, "/login");
        } else if (post && path.equals("/api/tour")) {
            user.run(() -> Spaces.saveMe("tour_done", true));
            json(x, 200, D.of("ok", true));
        } else return false;
        return true;
    }
}
