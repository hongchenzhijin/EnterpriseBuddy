package com.enterprisebuddy.util;

import com.enterprisebuddy.arrays.Dict;
import com.enterprisebuddy.arrays.SafeDict;

import java.nio.file.Path;
import java.util.function.Supplier;

/**
 * One person's private part of the app: their data/ folder and everything kept in memory for them. A thread works inside one
 * space at a time (run), and work handed to another thread takes its space along (carry). The web app switches the shared
 * default space off, so code that forgot its space fails instead of touching somebody else's data.
 */
public final class Space {
    private static final ThreadLocal<Space> CURRENT = new ThreadLocal<>();
    private static volatile Space fallback = new Space("", Disk.ROOT, true);

    public final String id;
    /** True for the Campus Crumb demo (guests, tests, the command line); false for an account, which starts empty. */
    public final boolean demo;
    volatile Path home;
    public volatile long seen = System.currentTimeMillis();
    /** When "seen" was last written to disk. */
    public volatile long noted;
    public volatile boolean closed;
    private final Dict<Object, Object> memory = new SafeDict<>();

    public Space(String id, Path home, boolean demo) {
        this.id = id;
        this.home = home.toAbsolutePath().normalize();
        this.demo = demo;
    }

    public static Space now() {
        Space s = CURRENT.get();
        if (s == null) s = fallback;
        if (s == null) throw new IllegalStateException("no user for this work");
        return s;
    }

    /** From now on every thread must be told whose data it works on. */
    public static void requireUser() {
        fallback = null;
    }

    public void run(Runnable work) {
        Space before = CURRENT.get();
        CURRENT.set(this);
        try {
            work.run();
        } finally {
            if (before == null) CURRENT.remove();
            else CURRENT.set(before);
        }
    }

    public <T> T call(Supplier<T> work) {
        Object[] out = new Object[1];
        run(() -> {
            out[0] = work.get();
        });
        @SuppressWarnings("unchecked") T t = (T) out[0];
        return t;
    }

    /** The same work, done in the space of the thread that calls this. */
    public static Runnable carry(Runnable work) {
        Space s = CURRENT.get();
        return s == null ? work : () -> s.run(work);
    }

    public static <T> Supplier<T> carryCall(Supplier<T> work) {
        Space s = CURRENT.get();
        return s == null ? work : () -> s.call(work);
    }

    /** A value that every space has its own copy of. */
    public static final class Own<T> {
        private final Supplier<T> first;

        public Own(Supplier<T> first) {
            this.first = first;
        }

        @SuppressWarnings("unchecked")
        public T get() {
            return (T) now().memory.computeIfAbsent(this, k -> first.get());
        }
    }
}
