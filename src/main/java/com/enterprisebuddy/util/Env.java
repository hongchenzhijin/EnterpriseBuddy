package com.enterprisebuddy.util;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Settings from environment variables; a local .env file (never committed) fills in whatever is not set. */
public final class Env {
    private Env() {}

    private static final Map<String, String> FILE = new HashMap<>();

    static {
        Path p = Disk.ROOT.resolve(".env");
        if (Disk.exists(p)) {
            for (String line : Disk.text(p).split("\n")) {
                int eq = line.indexOf('=');
                if (eq > 0 && !line.trim().startsWith("#")) FILE.put(line.substring(0, eq).trim(), Py.strip(line.substring(eq + 1).trim(), "\"'"));
            }
        }
    }

    /** System property, then environment variable, then .env; "" when none is set. */
    public static String get(String name) {
        return get(name, "");
    }

    public static String get(String name, String def) {
        for (String v : new String[]{System.getProperty(name), System.getenv(name), FILE.get(name)}) if (v != null && !v.isBlank()) return v.trim();
        return def;
    }

    public static int num(String name, int def) {
        return (int) Py.num(get(name), def);
    }
}
