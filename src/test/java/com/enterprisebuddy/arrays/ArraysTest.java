package com.enterprisebuddy.arrays;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The array classes must behave like the Java Collections they replace. Those are used here, in the test, only to compare. */
class ArraysTest {
    @Test
    void seqMatchesArrayList() {
        Random rng = new Random(1);
        Seq<Integer> mine = new Seq<>();
        List<Integer> java = new ArrayList<>();
        for (int i = 0; i < 20_000; i++) {
            int v = rng.nextInt(50), at = rng.nextInt(java.size() + 1);
            switch (rng.nextInt(7)) {
                case 0, 1, 2 -> assertEquals(java.add(v), mine.add(v));
                case 3 -> {
                    java.add(at, v);
                    mine.add(at, v);
                }
                case 4 -> assertEquals(java.remove((Object) v), mine.remove((Object) v));
                case 5 -> {
                    if (at < java.size()) assertEquals(java.remove(at), mine.remove(at));
                }
                default -> {
                    if (i % 50 == 0) {
                        assertEquals(java.removeIf(x -> x < 5), mine.removeIf(x -> x < 5));
                        java.sort(null);
                        mine.sort(null);
                    }
                }
            }
            assertEquals(java.size(), mine.size());
            assertEquals(java.indexOf(v), mine.indexOf(v));
        }
        assertEquals(java.toString(), mine.toString());
        assertThrows(IndexOutOfBoundsException.class, () -> mine.get(mine.size()));
    }

    @Test
    void dictsMatchJavaMaps() {
        compare(new Dict<>(), new LinkedHashMap<>());
        compare(new SafeDict<>(), new LinkedHashMap<>());
        compare(new SortedDict<>(), new TreeMap<>());
    }

    private static void compare(Dict<String, Integer> mine, Map<String, Integer> java) {
        Random rng = new Random(2);
        for (int i = 0; i < 20_000; i++) {
            String k = "k" + rng.nextInt(i < 10_000 ? 400 : 12);
            switch (rng.nextInt(5)) {
                case 0, 1 -> assertEquals(java.put(k, i), mine.put(k, i));
                case 2 -> assertEquals(java.merge(k, 1, Integer::sum), mine.merge(k, 1, Integer::sum));
                case 3 -> assertEquals(java.remove(k), mine.remove(k));
                default -> assertEquals(java.containsKey(k), mine.containsKey(k));
            }
            assertEquals(java.get(k), mine.get(k));
            assertEquals(java.size(), mine.size());
        }
        assertEquals(java.toString(), mine.toString());
    }

    @Test
    void threadsCanShareTheSafeOnes() throws InterruptedException {
        SafeDict<String, Integer> sums = new SafeDict<>();
        SafeSeq<Integer> list = new SafeSeq<>();
        Thread[] threads = new Thread[8];
        for (int t = 0; t < threads.length; t++) {
            threads[t] = new Thread(() -> {
                for (int i = 0; i < 2000; i++) {
                    sums.merge("k" + i % 20, 1, Integer::sum);
                    list.add(i);
                    if (i % 100 == 0) for (Integer x : list) assertTrue(x >= 0);
                }
            });
            threads[t].start();
        }
        for (Thread t : threads) t.join();
        assertEquals(16_000, list.size());
        assertEquals(16_000, sums.values().stream().sumInt(x -> x));
    }

    @Test
    void flowStopsEarly() {
        int[] seen = new int[1];
        assertEquals(6, Seq.of(1, 2, 3, 4, 5).stream().map(x -> {
            seen[0]++;
            return x * 2;
        }).filter(x -> x > 4).findFirst().orElseThrow());
        assertEquals(3, seen[0]);
        assertEquals("[3, 2]", Seq.of(1, 3, 2, 3).stream().distinct().sorted((a, b) -> b - a).limit(2).toList().toString());
        assertEquals("a-b", Flow.lines("a\nb\n").join("-"));
    }
}
