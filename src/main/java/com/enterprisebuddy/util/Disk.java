package com.enterprisebuddy.util;

import com.enterprisebuddy.arrays.Seq;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/** File locations, reading and writing the .txt data files, and atomic writing. */
public final class Disk {
    private Disk() {}

    /** The application folder (web/, agent_rules.md, the shipped data/). */
    public static final Path ROOT = Path.of(System.getProperty("eb.home", System.getenv().getOrDefault("EB_HOME", "."))).toAbsolutePath().normalize();

    /** The folder that holds the current user's data/. */
    public static Path home() {
        return Space.now().home;
    }

    /** Resolves a project-relative path: data/... follows useHome(), everything else is in the app folder. */
    public static Path path(String rel) {
        return (rel.equals("data") || rel.startsWith("data/") ? home() : ROOT).resolve(rel);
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

    /** Deletes a folder and everything in it. */
    public static void deleteTree(Path dir) {
        for (Path p : glob(dir, "*")) {
            if (Files.isDirectory(p)) deleteTree(p);
            else delete(p);
        }
        delete(dir);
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
    public static Seq<Path> glob(Path dir, String pattern) {
        Seq<Path> out = new Seq<>();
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
        Path home = home();
        return (a.startsWith(home) ? home : ROOT).relativize(a).toString().replace('\\', '/');
    }

    /** The record in a .txt data file (see {@link Lines}). */
    public static D doc(Path p) {
        if (Lines.read(text(p)) instanceof D d) return d;
        throw new IllegalArgumentException("not a record file: " + p.getFileName());
    }

    /** The record in a file, or an empty one when the file is missing. */
    public static D docOr(Path p) {
        return exists(p) ? doc(p) : new D();
    }

    /** Saves a D or a list, one record on each line. */
    public static void save(Path p, Object value) {
        write(p, Lines.write(value));
    }

    /** Every file below a folder, sorted by path. */
    public static Seq<Path> walk(Path dir) {
        Seq<Path> out = new Seq<>();
        for (Path p : glob(dir, "*")) {
            if (Files.isDirectory(p)) out.addAll(walk(p));
            else out.add(p);
        }
        return out;
    }

    // ------------------------------------------------------------ tables: a line of column names, then one line of values for each row
    /** Rows as header -> value. A short row has null for its missing cells; an absent file gives no rows. */
    public static Seq<D> table(Path p) {
        return exists(p) ? tableText(text(p)) : new Seq<>();
    }

    public static Seq<D> tableText(String text) {
        Seq<D> out = new Seq<>();
        Seq<Seq<String>> rows = tableRows(text);
        if (rows.isEmpty()) return out;
        Seq<String> head = rows.get(0);
        for (Seq<String> r : rows.subList(1, rows.size())) {
            if (r.size() == 1 && r.get(0).isEmpty()) continue;
            D d = new D();
            for (int i = 0; i < head.size(); i++) d.put(head.get(i), i < r.size() ? r.get(i) : null);
            out.add(d);
        }
        return out;
    }

    public static Seq<Seq<String>> tableRows(String t) {
        Seq<Seq<String>> rows = new Seq<>();
        Seq<String> row = new Seq<>();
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
                row = new Seq<>();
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

    public static String tableLine(Seq<?> cells) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            String v = Py.s(cells.get(i));
            if (i > 0) b.append(',');
            b.append(Py.search("[\",\\r\\n]", v) ? '"' + v.replace("\"", "\"\"") + '"' : v);
        }
        return b.append('\n').toString();
    }

    public static void writeTable(Path p, Seq<String> columns, Seq<D> rows) {
        StringBuilder b = new StringBuilder(tableLine(columns));
        for (D r : rows) {
            Seq<Object> cells = new Seq<>();
            for (String c : columns) cells.add(r.get(c));
            b.append(tableLine(cells));
        }
        write(p, b.toString());
    }
}
