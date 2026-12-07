package com.enterprisebuddy.server;

import com.enterprisebuddy.shopee.Sim;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;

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
 * Keeps data/ across restarts on Cloud Run, whose own disk is temporary. The app works on a fast local copy; every file that
 * differs from the shipped one is copied to a mounted Cloud Storage folder (DATA_DIR) a few seconds after it changes, and
 * copied back at the next start. The Shopee database changes all the time, so it is saved as a snapshot now and then.
 */
public final class StateSync {
    private static final String DB = "data/shopee/shopee.db";
    private final Path store;
    private Map<String, String> known;
    private final TreeSet<String> deleted = new TreeSet<>();

    /** Fills home with the shipped data/ plus what was saved in store (which may be null: nothing is kept). */
    public StateSync(Path home, Path store) throws IOException {
        this.store = store;
        copyTree(Disk.ROOT.resolve("data"), home.resolve("data"));
        Disk.useHome(home);
        if (store != null) {
            copyTree(store.resolve("data"), home.resolve("data"));
            Path list = store.resolve("deleted.json");
            if (Files.exists(list) && Json.parse(Files.readString(list)) instanceof List<?> l) for (Object rel : l) deleted.add(Py.str(rel));
            for (String rel : deleted) if (!Files.exists(store.resolve(rel))) Files.deleteIfExists(home.resolve(rel));
        }
        known = scan();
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
    private static Map<String, String> scan() throws IOException {
        Map<String, String> out = new HashMap<>();
        List<Path> files;
        try (Stream<Path> s = Files.walk(Disk.home().resolve("data"))) {
            files = s.toList();
        }
        for (Path p : files) {
            String rel = Disk.rel(p);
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
            Map<String, String> now = scan();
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
                Files.write(t, Files.readAllBytes(Disk.home().resolve(e.getKey())));
                known.put(e.getKey(), e.getValue());
                list |= deleted.remove(e.getKey());
            }
            if (list) Files.writeString(store.resolve("deleted.json"), Json.dumps(new ArrayList<>(deleted)));
        } catch (IOException | RuntimeException e) {
            System.err.println("saving to DATA_DIR failed, trying again soon: " + Py.msg(e));
        }
    }

    public synchronized void saveDatabase() {
        if (store == null) return;
        Path tmp = Disk.home().resolve("shopee-snapshot.db");
        try {
            Sim.backup(tmp);
            Files.createDirectories(store.resolve(DB).getParent());
            Files.write(store.resolve(DB), Files.readAllBytes(tmp));
            Files.deleteIfExists(tmp);
        } catch (IOException | RuntimeException e) {
            System.err.println("saving the Shopee world failed: " + Py.msg(e));
        }
    }

    /** Saves every few seconds, the database every five minutes, and everything once more when Cloud Run stops the instance. */
    public void start() {
        if (store == null) return;
        Thread t = new Thread(() -> {
            for (int i = 1; ; i++) {
                Py.sleep(3);
                save();
                if (i % 100 == 0) saveDatabase();
            }
        }, "state-sync");
        t.setDaemon(true);
        t.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            save();
            saveDatabase();
        }));
    }
}
