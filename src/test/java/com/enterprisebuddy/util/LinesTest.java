package com.enterprisebuddy.util;

import com.enterprisebuddy.arrays.Seq;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Whatever is saved in a .txt file must come back exactly the same. */
class LinesTest {
    private static void same(Object v) {
        String text = Lines.write(v);
        assertEquals(Json.dumps(v), Json.dumps(Lines.read(text)), text);
    }

    @Test
    void readsBackWhatItWrote() {
        Seq<Object> values = Seq.of("", " ", "a|b", "a=b", "x\\", "\\n", "line\nbreak\r\n", "\"quoted\"", "\"", "12", "-1.5", "1e5", "007", "true", "null", "{}", "[]", "[0]", "60110000001", "🍪 kuih — RM2",
                12, Long.MAX_VALUE, 0.1, -3.0, 1e20, true, false, null, new D(), new Seq<>(), Seq.of(Seq.of(1, "2"), new Seq<>()), D.of("a.b", 1, "c[0]", 2, "", 3, "d|e=f", D.of("x", Seq.of(D.of("y", null)))));
        for (Object v : values) {
            same(v);
            same(Seq.of(v));
            same(Seq.of(v, v));
            same(D.of("k", v));
            same(D.of("", v, "[]", v, "list", Seq.of(v, D.of("in", v))));
        }
        same(values);
    }

    @Test
    void oneRecordOnEachLine() {
        assertEquals("rules[]|id=R1|trigger.type=schedule|on=true\nrules[]|id=R2|phone=\"601\"\nlast=2026-12-08\n",
                Lines.write(D.of("rules", Seq.of(D.of("id", "R1", "trigger", D.of("type", "schedule"), "on", true), D.of("id", "R2", "phone", "601")), "last", "2026-12-08")));
        assertFalse(Lines.record(D.of("note", "two\nlines")).contains("\n"));
    }

    @Test
    void refusesBrokenLines() {
        for (String bad : Seq.of("", "no value", "a[]|b", "a[]|b[3]=1", "a[]|b=1|b.c=2", "a=\"open")) assertThrows(Lines.BadLineException.class, () -> Lines.read(bad), bad);
    }
}
