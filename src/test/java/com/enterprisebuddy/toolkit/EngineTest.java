package com.enterprisebuddy.toolkit;

import com.enterprisebuddy.arrays.Bag;
import com.enterprisebuddy.arrays.Seq;
import com.enterprisebuddy.arrays.SortedBag;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Json;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The numbers must match results that an independent script recorded before the engine was written. */
class EngineTest {
    private static final Path FIXTURES = Path.of("src/test/resources/fixtures");

    private static Object plain(Object v) {
        return Json.parse(Json.sorted(v));
    }

    @ParameterizedTest
    @ValueSource(strings = {"sample", "golden_mini", "invalid_data"})
    void matchesTheRecordedResults(String name) {
        Path data = name.equals("sample") ? Path.of("data/sample") : FIXTURES.resolve(name);
        D want = Json.obj(Disk.text(FIXTURES.resolve("expected_" + name + ".json")));
        Core.Config cfg = new Core.Config();
        Core.Validation v = Core.validate(data, cfg);
        D got = Core.calculate(v, cfg);
        assertEquals(plain(want.get("metrics")), plain(got.get("metrics")));
        assertEquals(plain(want.get("per_product")), plain(got.get("per_product")));
        D stock = want.d("stock_and_replenishment");
        for (String pid : stock.keySet()) {
            for (String k : Seq.of("window_units", "average_daily_units", "stock_on_hand", "days_of_stock", "target_stock_units", "replenishment_units", "coverage_note")) {
                assertEquals(plain(stock.d(pid).get(k)), plain(got.d("stock_and_replenishment").d(pid).get(k)), pid + " " + k);
            }
        }
        assertEquals(want.d("sales_processing").i("eligible_lines"), got.i("eligible_lines"));
        Bag<String> issues = want.ds("data_quality_issues").stream().map(i -> i.s("file") + "|" + i.s("row_or_id") + "|" + i.s("issue") + "|" + i.s("severity")).toBag();
        assertEquals(issues, v.issues.stream().map(i -> i.file() + "|" + i.rowOrId() + "|" + i.issue() + "|" + i.severity()).toBag());
    }

    private static D supplier(String name, String price, String moq, String delivery, String type, String updated, String location) {
        return D.of("supplier_name", name, "comparable_price", price, "minimum_order", moq, "delivery_or_lead_time", delivery, "seller_type", type, "listing_updated_within_90d", updated, "location", location);
    }

    @Test
    void scoresSuppliersLikeTheHandWorkedExample() {
        Seq<D> s = Suppliers.scoreMaterial(Seq.of(supplier("BakeMart Malaysia", "28.00", "5 kg", "2 days", "official_shop", "yes", "Malaysia"),
                supplier("Cocoa Supply Co", "33.00", "20 kg", "4 days", "rated_seller", "yes", "Malaysia"), supplier("GlobalBake", "30.50", "25 kg", "12 days", "official_shop", "no", "Overseas")),
                "full", new BigDecimal("9360"), new BigDecimal("30100"), "g");
        assertEquals(Seq.of("100.00", "78.94", "54.72"), s.stream().map(r -> r.s("score")).toList());
        assertEquals("BakeMart Malaysia", s.get(0).s("supplier_name"));
    }

    @Test
    void neverRecommendsUnpricedUnavailableOrSubstituteGoods() {
        Seq<D> s = Suppliers.scoreMaterial(Seq.of(D.of("supplier_name", "Quote", "comparable_price", ""), D.of("supplier_name", "Gone", "comparable_price", "5", "available", "no"),
                D.of("supplier_name", "Spread", "comparable_price", "6", "material_match", "no"), D.of("supplier_name", "Good", "comparable_price", "9", "available", "yes", "material_match", "yes")), "light", null, null, null);
        assertEquals(Seq.of("Good"), s.stream().filter(r -> r.s("recommended").equals("yes")).map(r -> r.s("supplier_name")).toList());
        assertNull(s.stream().filter(r -> r.s("supplier_name").equals("Quote")).findFirst().orElseThrow().get("score"));
    }

    @Test
    void splitsCommandsLikeAShell() {
        assertEquals(Seq.of("order", "2 cookies, don't rush", "a b"), Toolkit.split("order \"2 cookies, don't rush\" a\\ b"));
        Seq<String> tricky = Seq.of("faq", "say \"hi\" \\ ok", "");
        assertEquals(tricky, Toolkit.split(Toolkit.join(tricky)));
    }

    @Test
    void theAgentCanOnlyReadAndApprovedCommandsAreChecked() {
        for (String ok : Seq.of("po list", "brief", "nearby \"UM\" --kind suppliers", "shopee-report orders")) assertTrue(Toolkit.readOnly(Toolkit.split(ok)), ok);
        for (String no : Seq.of("po mark-paid PO-1", "po draft", "order x", "refund A 1", "shopee-approve SP12345678", "full", "jobad", "briefs", "")) assertFalse(Toolkit.readOnly(Toolkit.split(no)), no);
        for (String ok : Seq.of("po mark-paid PO-2026-09-30-02", "order \"2 cookies\"", "shopee-approve SP0a1b2c3d")) assertTrue(Toolkit.approvable(Toolkit.split(ok)), ok);
        for (String no : Seq.of("refund A 1", "full", "po mark-paid ../x", "po mark-paid PO-1 extra", "shopee-approve SPzz")) assertFalse(Toolkit.approvable(Toolkit.split(no)), no);
    }
}
