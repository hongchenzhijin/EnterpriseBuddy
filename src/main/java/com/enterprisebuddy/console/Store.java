package com.enterprisebuddy.console;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Json;

import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** The owner's app data: JSON files in data/workspace. Every read-modify-write runs under one re-entrant lock. */
public final class Store {
    private Store() {}

    public static final Object LOCK = new Object();

    public static <T> T locked(Supplier<T> work) {
        synchronized (LOCK) {
            return work.get();
        }
    }

    public static Path file(String name) {
        return Disk.path("data/workspace/" + name);
    }

    private static Object read(Path p) {
        try {
            return Disk.exists(p) ? Json.parse(Disk.text(p)) : null;
        } catch (UncheckedIOException | IllegalArgumentException e) {
            return null;
        }
    }

    /** The object in a file, or null when it is missing or unreadable. */
    public static D obj(Path p) {
        return read(p) instanceof D d ? d : null;
    }

    public static D objOr(Path p) {
        D d = obj(p);
        return d == null ? new D() : d;
    }

    /** The list of objects in a file; empty when missing. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static List<D> rows(String name) {
        return read(file(name)) instanceof List<?> l ? (List) l : new ArrayList<>();
    }

    public static void write(Path p, Object value) {
        Disk.write(p, Json.pretty(value));
    }

    public static void write(String name, Object value) {
        write(file(name), value);
    }
}
