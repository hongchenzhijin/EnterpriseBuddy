package com.enterprisebuddy.server;

import com.enterprisebuddy.agent.Runs;
import com.enterprisebuddy.console.Automations;
import com.enterprisebuddy.console.Store;
import com.enterprisebuddy.console.Tasks;
import com.enterprisebuddy.shopee.Sim;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Py;
import com.enterprisebuddy.util.Space;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Everybody who is using the app. An account ("u...") keeps its data: in .accounts/ on this computer, or in the DATA_DIR bucket on
 * Cloud Run. A guest ("g...") gets a fresh copy of the demo that is deleted at sign-out or after an hour without use.
 */
final class Spaces {
    private Spaces() {}

    private static final int MAX_GUESTS = 20;  // each one has its own demo data and Shopee world on the (in-memory) disk
    private static final long MINUTE = 60_000, DAY = 1440 * MINUTE, GUEST_KEPT = 60 * MINUTE, ACCOUNT_JOBS = 7 * DAY;
    private static final Map<String, Space> OPEN = new ConcurrentHashMap<>();
    private static final Map<String, StateSync> SYNC = new ConcurrentHashMap<>();
    private static Path work, store;
    private static boolean local;

    /** keep is the folder that survives a restart; null keeps accounts only until the next one. synced: work on a local copy of it. */
    static synchronized void init(Path keep, boolean synced) throws IOException {
        work = Files.createTempDirectory("enterprise-buddy");
        store = keep;
        local = keep != null && !synced;
    }

    private static Path kept(String id) {
        return store.resolve("accounts").resolve(id);
    }

    private static Path profile() {
        return Store.file("account.json");
    }

    /** The signed-in person's name, email and whether they have seen the tutorial. */
    static D me() {
        return Store.objOr(profile());
    }

    static void saveMe(Object... kv) {
        synchronized (Store.LOCK) {
            Store.write(profile(), me().set(kv));
        }
    }

    /** The open space, or for an account its saved one; null when it no longer exists. */
    static Space find(String id) {
        Space s = OPEN.get(id);
        if (s == null && id.startsWith("u") && store != null && Files.exists(kept(id).resolve("data/workspace/account.json"))) s = account(id);
        if (s != null) {
            long now = System.currentTimeMillis();
            s.seen = now;
            if (!s.demo && now - s.noted > DAY) {
                s.noted = now;
                s.run(() -> saveMe("seen", now));
            }
        }
        return s;
    }

    static synchronized Space account(String id) {
        Space s = OPEN.get(id);
        if (s != null) return s;
        Space made = new Space(id, local ? kept(id) : work.resolve(id), false);
        try {
            StateSync.ship(Disk.ROOT, made);
            StateSync sync = new StateSync(made, store == null || local ? null : kept(id));
            boot(made);
            SYNC.put(id, sync);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        OPEN.put(id, made);
        return made;
    }

    static synchronized Space guest() {
        List<Space> guests = new ArrayList<>(OPEN.values().stream().filter(s -> s.demo).sorted(Comparator.comparingLong(s -> s.seen)).toList());
        while (guests.size() >= MAX_GUESTS) close(guests.remove(0));
        String id = "g" + Py.hex(24);
        Space s = new Space(id, work.resolve(id), true);
        try {
            StateSync.ship(Disk.ROOT, s);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        s.run(() -> saveMe("name", "Guest", "guest", true));
        boot(s);
        OPEN.put(id, s);
        return s;
    }

    /** Loads saved work. */
    private static void boot(Space s) {
        s.run(() -> {
            Tasks.recover();
            Runs.loadSaved();
            Automations.load();
            if (!s.demo) return;
            Sim.install(false);
            Views.ensureShopeeBusiness();
        });
    }

    /** Deletes a guest's demo. */
    static synchronized void close(Space s) {
        if (!s.demo || OPEN.remove(s.id) == null) return;
        s.closed = true;
        s.run(() -> {
            Runs.live().forEach(r -> Runs.stop(r.id()));
            Sim.close();
        });
        try (Stream<Path> files = Files.walk(s.call(Disk::home))) {
            for (Path p : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        } catch (IOException | UncheckedIOException e) {
            System.err.println("could not delete a guest's files: " + Py.msg(e));
        }
    }

    static void dropOldGuests() {
        long old = System.currentTimeMillis() - GUEST_KEPT;
        OPEN.values().stream().filter(s -> s.demo && s.seen < old).forEach(Spaces::close);
    }

    /** Whose background jobs run: guests with the page open, and accounts used in the last minutes (or, for 0, the last week). */
    static List<Space> active(int minutes) {
        long now = System.currentTimeMillis();
        return OPEN.values().stream().filter(s -> now - s.seen < (minutes > 0 ? minutes * MINUTE : s.demo ? 5 * MINUTE : ACCOUNT_JOBS)).toList();
    }

    /** After a restart: opens the accounts used in the last week, so their auto-replies and scheduled posts go on. */
    static void openRecent() {
        if (store == null) return;
        for (Path dir : Disk.glob(store.resolve("accounts"), "u*")) {
            try {
                D me = Store.objOr(dir.resolve("data/workspace/account.json"));
                long seen = me.lng("seen");
                if (System.currentTimeMillis() - seen > ACCOUNT_JOBS || OPEN.containsKey(dir.getFileName().toString())) continue;
                account(dir.getFileName().toString()).seen = seen;
            } catch (RuntimeException e) {
                System.err.println("could not open an account: " + Py.msg(e));
            }
        }
    }

    static void save(boolean database) {
        SYNC.values().forEach(s -> {
            s.save();
            if (database) s.saveDatabase();
        });
    }
}
