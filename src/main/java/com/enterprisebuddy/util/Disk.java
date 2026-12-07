package com.enterprisebuddy.util;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/** File locations, text/JSON/CSV reading and atomic writing. */
public final class Disk {
    private Disk() {}

    /** The application folder (web/, agent_rules.md, the shipped data/). */
    public static final Path ROOT = Path.of(System.getProperty("eb.home", System.getenv().getOrDefault("EB_HOME", "."))).toAbsolutePath().normalize();
    private static volatile Path home = ROOT;

    /** Moves data/ to another writable folder. */
    public static void useHome(Path p) {
        home = p.toAbsolutePath().normalize();
    }

    public static Path home() {
        return home;
    }

    /** Resolves a project-relative path: data/... follows useHome(), everything else is in the app folder. */
    public static Path path(String rel) {
        return (rel.equals("data") || rel.startsWith("data/") ? home : ROOT).resolve(rel);
    }

    public static String text(Path p) {
        try {
            String t = Files.readString(p, StandardCharsets.UTF_8);
            return (t.startsWith("﻿") ? t.substring(1) : t).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static byte[] bytes(Path p) {
        try {
            return Files.readAllBytes(p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void write(Path p, String text) {
        writeBytes(p, text.getBytes(StandardCharsets.UTF_8));
    }

    /** Writes to a temporary file first, then swaps it in, so readers never see half a file. */
    public static void writeBytes(Path p, byte[] data) {
        try {
            Files.createDirectories(p.getParent());
            Path tmp = p.resolveSibling(p.getFileName() + "." + Py.hex(6) + ".tmp");
            Files.write(tmp, data);
            for (int i = 0; ; i++) {
                try {
                    Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
                    return;
                } catch (IOException e) {  // Windows: the target may be open for reading for a moment
                    if (i == 20) {
                        Files.deleteIfExists(tmp);
                        throw e;
                    }
                    Py.sleep(0.025);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static synchronized void append(Path p, String text) {
        try {
            Files.createDirectories(p.getParent());
            Files.writeString(p, text, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static boolean exists(Path p) {
        return Files.exists(p);
    }

    public static void delete(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void copy(Path a, Path b) {
        try {
            Files.createDirectories(b.getParent());
            Files.copy(a, b, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void move(Path a, Path b) {
        try {
            Files.createDirectories(b.getParent());
            Files.move(a, b, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Files in a folder whose name matches a glob, sorted by name; empty when the folder is missing. */
    public static List<Path> glob(Path dir, String pattern) {
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (var ds = Files.newDirectoryStream(dir, pattern)) {
            ds.forEach(out::add);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        out.sort((a, b) -> a.getFileName().toString().compareTo(b.getFileName().toString()));
        return out;
    }

    public static String stem(Path p) {
        String n = p.getFileName().toString();
        int i = n.lastIndexOf('.');
        return i > 0 ? n.substring(0, i) : n;
    }

    /** Project-relative path with forward slashes. */
    public static String rel(Path p) {
        Path a = p.toAbsolutePath().normalize();
        return (a.startsWith(home) ? home : ROOT).relativize(a).toString().replace('\\', '/');
    }

    public static D json(Path p) {
        return Json.obj(text(p));
    }

    /** The JSON object in a file, or an empty one when the file is missing. */
    public static D jsonOr(Path p) {
        return exists(p) ? json(p) : new D();
    }

    // ------------------------------------------------------------ CSV
    /** Rows as header -> value. A short row has null for its missing cells; an absent file gives no rows. */
    public static List<D> csv(Path p) {
        return exists(p) ? csvText(text(p)) : new ArrayList<>();
    }

    public static List<D> csvText(String text) {
        List<D> out = new ArrayList<>();
        List<List<String>> rows = csvRows(text);
        if (rows.isEmpty()) return out;
        List<String> head = rows.get(0);
        for (List<String> r : rows.subList(1, rows.size())) {
            if (r.size() == 1 && r.get(0).isEmpty()) continue;
            D d = new D();
            for (int i = 0; i < head.size(); i++) d.put(head.get(i), i < r.size() ? r.get(i) : null);
            out.add(d);
        }
        return out;
    }

    public static List<List<String>> csvRows(String t) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false, any = false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (quoted) {
                if (c != '"') cell.append(c);
                else if (i + 1 < t.length() && t.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else quoted = false;
            } else if (c == '"' && cell.isEmpty()) {
                quoted = true;
                any = true;
            } else if (c == ',') {
                row.add(cell.toString());
                cell.setLength(0);
                any = true;
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < t.length() && t.charAt(i + 1) == '\n') i++;
                row.add(cell.toString());
                cell.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
                any = false;
            } else {
                cell.append(c);
                any = true;
            }
        }
        if (any || !cell.isEmpty()) {
            row.add(cell.toString());
            rows.add(row);
        }
        return rows;
    }

    public static String csvLine(List<?> cells) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            String v = Py.s(cells.get(i));
            if (i > 0) b.append(',');
            b.append(Py.search("[\",\\r\\n]", v) ? '"' + v.replace("\"", "\"\"") + '"' : v);
        }
        return b.append('\n').toString();
    }

    public static void writeCsv(Path p, List<String> columns, List<D> rows) {
        StringBuilder b = new StringBuilder(csvLine(columns));
        for (D r : rows) {
            List<Object> cells = new ArrayList<>();
            for (String c : columns) cells.add(r.get(c));
            b.append(csvLine(cells));
        }
        write(p, b.toString());
    }
}
