package com.enterprisebuddy.server;

import com.enterprisebuddy.shopee.Sim;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;
import com.enterprisebuddy.util.Space;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Keeps one account's data/ across restarts on Cloud Run, whose own disk is temporary. The app works on a fast local copy; every file that
 * differs from the shipped one is copied to a mounted Cloud Storage folder (DATA_DIR) a few seconds after it changes, and
 * copied back at the next start. The Shopee database changes all the time, so it is saved as a snapshot now and then.
 */
public final class StateSync {
    private static final String DB = "data/shopee/shopee.db";
    /** Made while the app runs, so never part of the demo a guest starts with (the same list as in .gitignore). */
    private static final String RUNTIME = "data/(workspace|shopee/(shopee\\.(db|tmp).*|agent\\.json)|output/(console_runs|console_audit\\.jsonl|plans|media|scraped))(/.*)?";
    /** All an account starts with: the how-to guides and what the demo Shopee page needs. */
    private static final String BASICS = "data(/(guides(/.*)?|shopee(/(shopee_seed\\.db\\.gz|sim_text\\.json|seller-costs\\.csv))?))?";
    private final Space space;
    private final Path store;
    private Map<String, String> known = new HashMap<>();
    private final TreeSet<String> deleted = new TreeSet<>();

    /** Copies the shipped data/ into a space: the whole demo, or the basics for an account. */
    static void ship(Path app, Space space) throws IOException {
        Path to = space.call(Disk::home);
        try (Stream<Path> s = Files.walk(app.resolve("data"))) {
            for (Path p : (Iterable<Path>) s::iterator) {
                String rel = app.relativize(p).toString().replace('\\', '/');
                if (space.demo ? Py.full(RUNTIME, rel) : !Py.full(BASICS, rel)) continue;
                if (Files.isDirectory(p)) Files.createDirectories(to.resolve(rel));
                else Files.copy(p, to.resolve(rel), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** Adds what was saved in store (null: nothing is kept) to the space's shipped data. */
    StateSync(Space space, Path store) throws IOException {
        this.space = space;
        this.store = store;
        if (store == null) return;
        Path home = space.call(Disk::home), list = store.resolve("deleted.json");
        copyTree(store.resolve("data"), home.resolve("data"));
        if (Files.exists(list) && Json.parse(Files.readString(list)) instanceof List<?> l) for (Object rel : l) deleted.add(Py.str(rel));
        for (String rel : deleted) if (!Files.exists(store.resolve(rel))) Files.deleteIfExists(home.resolve(rel));
        known = scan(home);
    }

    private static void copyTree(Path from, Path to) throws IOException {
        if (!Files.isDirectory(from)) return;
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                Path t = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(t);
                else if (!p.toString().endsWith(".tmp")) Files.copy(p, t, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** Path → size and change time of every file worth keeping. */
    private static Map<String, String> scan(Path home) throws IOException {
        Map<String, String> out = new HashMap<>();
        List<Path> files;
        try (Stream<Path> s = Files.walk(home.resolve("data"))) {
            files = s.toList();
        }
        for (Path p : files) {
            String rel = home.relativize(p).toString().replace('\\', '/');
            if (rel.startsWith(DB) || rel.endsWith(".tmp")) continue;
            try {
                BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class);
                if (a.isRegularFile()) out.put(rel, a.size() + ":" + a.lastModifiedTime());
            } catch (IOException e) {
                // removed while looking
            }
        }
        return out;
    }

    /** Copies what changed since the last call. A failed copy is tried again next time. */
    public synchronized void save() {
        if (store == null) return;
        try {
            Path home = space.call(Disk::home);
            Map<String, String> now = scan(home);
            boolean list = false;
            for (String rel : new ArrayList<>(known.keySet())) {
                if (now.containsKey(rel)) continue;
                Files.deleteIfExists(store.resolve(rel));
                known.remove(rel);
                list |= deleted.add(rel);
            }
            for (Map.Entry<String, String> e : now.entrySet()) {
                if (e.getValue().equals(known.get(e.getKey()))) continue;
                Path t = store.resolve(e.getKey());
                Files.createDirectories(t.getParent());
                Files.write(t, Files.readAllBytes(home.resolve(e.getKey())));
                known.put(e.getKey(), e.getValue());
                list |= deleted.remove(e.getKey());
            }
            if (list) Files.writeString(store.resolve("deleted.json"), Json.dumps(new ArrayList<>(deleted)));
        } catch (IOException | RuntimeException e) {
            System.err.println("saving to DATA_DIR failed, trying again soon: " + Py.msg(e));
        }
    }

    public synchronized void saveDatabase() {
        Path home = space.call(Disk::home), tmp = home.resolve("shopee-snapshot.db");
        if (store == null || !Files.exists(home.resolve(DB))) return;
        try {
            Files.deleteIfExists(tmp);
            space.run(() -> Sim.backup(tmp));
            Files.createDirectories(store.resolve(DB).getParent());
            Files.write(store.resolve(DB), Files.readAllBytes(tmp));
            Files.deleteIfExists(tmp);
        } catch (IOException | RuntimeException e) {
            System.err.println("saving the Shopee world failed: " + Py.msg(e));
        }
    }
}
