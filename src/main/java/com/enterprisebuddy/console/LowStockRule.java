package com.enterprisebuddy.console;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Py;

import java.time.OffsetDateTime;

import static com.enterprisebuddy.util.Py.g;

/** Orders when the ingredient is at or below its low level, or when the product made from it must be restocked. */
final class LowStockRule extends ReorderRule {
    LowStockRule(D rule) {
        super(rule);
    }

    @Override
    public Answer due(OffsetDateTime now) {
        D stock = Automations.stockOf(rule.s("business_id"), rule.s("material"));
        Answer low = isLow(stock);
        if (!low.yes()) return low;
        D po = rule.b("po_id") ? Automations.po(rule.s("po_id")) : null;
        OffsetDateTime paid = Py.when(rule.get("paid_at")), counted = stock == null ? null : Py.when(stock.get("counted_at"));
        if (paid != null && (counted == null || !counted.isAfter(paid))) return new Answer(false, low.why() + " — already paid, update the count when it arrives");
        if (po != null && po.s("status").equals("paid")) return new Answer(false, low.why() + " — already paid, waiting for delivery");
        return new Answer(true, "stock is low: " + low.why());
    }

    private Answer isLow(D stock) {
        if (stock != null && stock.b("threshold")) {
            return new Answer(stock.f("qty") <= stock.f("threshold"), rule.s("material") + " " + g(stock.f("qty")) + " " + stock.s("unit") + " vs low level " + g(stock.f("threshold")) + " " + stock.s("unit"));
        }
        D s = Automations.ops(trigger.s("product_id"));
        if (s.isEmpty()) return new Answer(false, "no stock data");
        return new Answer(s.i("stock_on_hand") <= s.i("reorder_point") || s.b("reorder_trigger"), s.s("product_name") + " stock " + Py.str(s.get("stock_on_hand")) + " vs reorder point " + s.s("reorder_point"));
    }

    @Override
    Automations.Topup amount(D stock, String pack) {
        return Automations.topup(stock, pack);
    }
}
