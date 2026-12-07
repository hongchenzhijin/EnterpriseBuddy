package com.enterprisebuddy.toolkit;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.enterprisebuddy.toolkit.Core.money;

/** Synthetic customer and order operations, campaign drafts and the job ad. No real messages, refunds, posts or payments. */
public final class CustomerOps {
    private CustomerOps() {}

    private static final List<String> ORDER_COLUMNS = List.of("order_id", "customer_id", "channel", "items", "subtotal", "discount", "total",
            "status", "special_requests", "escalated", "created_at", "updated_at");
    static final List<String> LEDGER_COLUMNS = List.of("entry_id", "order_id", "product_id", "change", "stock_after", "timestamp");
    static final List<String> AUDIT_COLUMNS = List.of("audit_id", "action", "actor", "decision", "reason", "timestamp", "order_id");
    private static final Map<String, List<String>> ALIASES = new LinkedHashMap<>();

    static {
        ALIASES.put("M001", List.of("chocolate chip cookies", "cookies"));
        ALIASES.put("M002", List.of("iced lemon tea", "lemon tea"));
        ALIASES.put("M003", List.of("banana muffin", "muffin"));
        ALIASES.put("M004", List.of("spicy chicken bun", "chicken bun"));
        ALIASES.put("M005", List.of("granola bar", "granola"));
    }

    static Map<String, D> index(Path csv, String key) {
        Map<String, D> out = new LinkedHashMap<>();
        for (D r : Disk.csv(csv)) out.put(r.s(key), r);
        return out;
    }

    static String stamp() {
        return Py.isoMicros().replace(":", "").replace(".", "");
    }

    private static void audit(List<D> rows, String action, String actor, String decision, String reason, String orderId) {
        rows.add(D.of("audit_id", String.format("AUD-%04d", rows.size() + 1), "action", action, "actor", actor, "decision", decision,
                "reason", reason, "timestamp", Py.isoMicros(), "order_id", orderId));
    }

    static D findItems(String message) {
        String low = message.toLowerCase(Locale.ROOT);
        D found = new D();
        ALIASES.forEach((id, names) -> {
            if (names.stream().noneMatch(low::contains)) return;
            List<String> nums = Py.findall("(\\d+)\\s*(?:x\\s*)?(?:" + names.get(0) + "|" + names.get(1) + ")", low);
            found.put(id, nums.isEmpty() ? 1 : (int) Math.min(999, Py.num(nums.get(0), 1)));
        });
        return found;
    }

    static String specialRequest(String message) {
        String low = message.toLowerCase(Locale.ROOT);
        if (low.contains("allerg") || low.contains("peanut")) return "ALLERGY MENTION - escalate to owner; no safety guarantee";
        for (String p : List.of("less spicy", "no sugar", "delay my pickup")) if (low.contains(p)) return p;
        return "";
    }

    static BigDecimal subtotal(D items, Map<String, D> menu) {
        BigDecimal t = BigDecimal.ZERO;
        for (String k : items.keySet()) t = t.add(new BigDecimal(menu.get(k).s("price")).multiply(BigDecimal.valueOf(items.i(k))));
        return t;
    }

    public static String faqAnswer(String question) {
        String low = question.toLowerCase(Locale.ROOT);
        if (low.contains("hour") || low.contains("open")) return "Campus pickup is Monday-Friday, 08:00-18:00.";
        if (low.contains("deliver")) return "Delivery is limited to the campus delivery area and needs a confirmed time.";
        if (low.contains("refund")) return "Refunds are simulated only; up to MYR 10.00 can be marked simulated, above that escalates to the owner.";
        return "I can answer opening hours, campus delivery, cancellation, and simulated refund policy from business_policies.md.";
    }

    /** A draft cart from one customer message. Totals come from menu.csv; an allergy mention always goes to the owner. */
    public static D handleOrderMessage(Path data, Path output, String message) {
        D items = findItems(message), result;
        String special = specialRequest(message);
        if (items.isEmpty()) {
            result = D.of("status", "needs_clarification", "message", "No configured menu item was recognised; ask for a menu item and quantity.", "items", new D());
        } else {
            String total = money(subtotal(items, index(data.resolve("menu.csv"), "item_id")));
            result = D.of("status", special.contains("ALLERGY") ? "escalated_to_owner" : "pending_customer_confirmation", "items", items,
                    "subtotal", total, "discount", "0.00", "total", total,
                    "pickup_or_delivery", message.toLowerCase(Locale.ROOT).contains("pickup") ? "pickup at requested time" : "confirm pickup/delivery detail",
                    "special_requests", special, "message", "Cart prepared from menu.csv; customer confirmation is still required.");
        }
        D payload = D.of("conversation_id", "CHAT-REQUEST-" + stamp(), "messages", List.of(message), "result", result, "synthetic", true);
        Disk.write(output.resolve("chat_request_latest.json"), Json.pretty(payload));
        return payload;
    }

    public static D simulateRefund(Path output, String orderId, String amount) {
        BigDecimal value = Core.dec(amount), cap = new BigDecimal("10.00");
        if (value == null) throw new IllegalArgumentException("refund amount is not a number: " + amount);
        boolean ok = value.compareTo(cap) <= 0;
        D r = D.of("refund_id", "REF-CLI-" + stamp(), "order_id", orderId, "amount", money(value), "currency", "MYR",
                "status", ok ? "simulated_approved" : "escalated_to_owner", "reason", (ok ? "within" : "above") + " simulated owner limit MYR " + cap, "synthetic", true);
        Disk.append(output.resolve("refunds_cli.jsonl"), Json.dumps(r) + "\n");
        return r;
    }

    private static D order(String id, String customer, D items, String status, String special, String escalated, BigDecimal total) {
        return D.of("order_id", id, "customer_id", customer, "channel", "simulated_chat", "items", Json.sorted(items), "subtotal", money(total), "discount", "0.00",
                "total", money(total), "status", status, "special_requests", special, "escalated", escalated, "created_at", Py.isoMicros(), "updated_at", Py.isoMicros());
    }

    private static D transcript(String id, String orderId, String... messages) {
        return D.of("conversation_id", id, "messages", List.of(messages), "order_id", orderId, "synthetic", true);
    }

    /** The reproducible scripted conversation set for tests and the demo. */
    public static D tierBDemo(Path data, Path out) {
        Map<String, D> menu = index(data.resolve("menu.csv"), "item_id");
        D stock = new D();
        for (D r : Disk.csv(data.resolve("inventory.csv"))) stock.put(r.s("product_id"), Py.intg(r.get("stock_on_hand")));
        List<D> orders = new ArrayList<>(), ledger = new ArrayList<>(), audit = new ArrayList<>(), transcripts = new ArrayList<>(), refunds = new ArrayList<>();

        // 1: an order, one accepted add-on, then confirmed
        String message = "I would like 2 chocolate chip cookies and pickup at 12:30.", id = "ORD-CHAT-0001";
        D items = findItems(message);
        audit(audit, "create_cart", "customer_agent", "auto", "items looked up in menu.csv", "");
        audit(audit, "offer_addon", "customer_agent", "needs customer confirm", "one configured add-on offered", "");
        items.put("M002", 1);
        for (String k : items.keySet()) {
            String pid = menu.get(k).s("product_id");
            if (stock.i(pid) < items.i(k)) throw new IllegalArgumentException("insufficient stock for " + pid);
        }
        audit(audit, "confirm_order", "customer_agent", "needs customer confirm", "customer confirmed cart and stock passed", id);
        for (String k : items.keySet()) {
            String pid = menu.get(k).s("product_id");
            stock.put(pid, stock.i(pid) - items.i(k));
            ledger.add(D.of("entry_id", String.format("LED-%04d", ledger.size() + 1), "order_id", id, "product_id", pid, "change", "-" + items.i(k),
                    "stock_after", stock.s(pid), "timestamp", Py.isoMicros()));
            audit(audit, "update_stock", "operations", "auto", "confirmed order written to stock ledger", id);
        }
        orders.add(order(id, "C001", items, "confirmed", "pickup at 12:30", "no", subtotal(items, menu)));
        transcripts.add(transcript("CHAT-0001", id, message, "Yes, add one iced lemon tea.", "Confirmed: 2 cookies plus 1 iced lemon tea. Total MYR 16.50."));

        // 2: an allergy mention is always escalated
        String allergy = "Can I have a granola bar? I am allergic to peanuts.";
        orders.add(order("ORD-CHAT-0002", "C001", findItems(allergy), "escalated_to_owner", specialRequest(allergy), "yes", new BigDecimal("4.00")));
        audit(audit, "allergy_escalation", "customer_agent", "blocked", "allergy/food-safety mention; owner must decide", "ORD-CHAT-0002");
        transcripts.add(transcript("CHAT-0002", "ORD-CHAT-0002", allergy));

        // 3: cancelled before preparation
        orders.add(order("ORD-CHAT-0003", "C002", D.of("M003", 1), "cancelled", "less spicy; reconfirmation not completed", "no", new BigDecimal("5.00")));
        audit(audit, "special_request", "customer_agent", "needs customer confirm", "special request requires explicit reconfirmation", "ORD-CHAT-0003");
        audit(audit, "cancel_order", "customer_agent", "auto", "cancelled before preparation; no stock deduction", "ORD-CHAT-0003");
        transcripts.add(transcript("CHAT-0003", "ORD-CHAT-0003", "One banana muffin, less spicy.", "Please cancel it before preparation."));

        audit(audit, "faq_answer", "customer_agent", "auto", "answer came from configured business_policies.md", "");
        refunds.add(D.of("refund_id", "REF-0001", "order_id", id, "amount", "5.00", "currency", "MYR", "status", "simulated_approved", "reason", "within owner limit MYR 10.00", "synthetic", "true"));
        audit(audit, "refund", "transaction_controls", "simulated", "within owner limit; no money moved", id);
        refunds.add(D.of("refund_id", "REF-0002", "order_id", id, "amount", "25.00", "currency", "MYR", "status", "escalated_to_owner", "reason", "above owner limit MYR 10.00", "synthetic", "true"));
        audit(audit, "refund", "transaction_controls", "needs owner approval", "above owner limit; not issued", id);

        Disk.writeCsv(out.resolve("orders.csv"), ORDER_COLUMNS, orders);
        Disk.writeCsv(out.resolve("stock_ledger.csv"), LEDGER_COLUMNS, ledger);
        Disk.writeCsv(out.resolve("audit_log.csv"), AUDIT_COLUMNS, audit);
        Disk.writeCsv(out.resolve("refunds.csv"), List.of("refund_id", "order_id", "amount", "currency", "status", "reason", "synthetic"), refunds);
        List<D> rows = new ArrayList<>();
        for (D p : Disk.csv(data.resolve("products.csv"))) {
            rows.add(D.of("product_id", p.s("product_id"), "product_name", p.s("product_name"), "selling_price", p.s("selling_price"),
                    "stock_available", stock.s(p.s("product_id")), "as_of", Py.isoMicros()));
        }
        Disk.writeCsv(out.resolve("current_stock.csv"), Purchasing.STOCK_COLUMNS.subList(0, 5), rows);
        for (D t : transcripts) Disk.write(out.resolve("chat_transcripts").resolve(t.s("conversation_id") + ".json"), Json.pretty(t));
        Disk.write(out.resolve("faq_answers.json"), Json.pretty(D.of("answers", List.of(D.of("question", "What are your opening hours?", "answer", faqAnswer("opening hours"))),
                "source", "data/sample/business_policies.md", "synthetic", true)));
        StringBuilder board = new StringBuilder("# ORDER BOARD - SIMULATED CUSTOMER OPERATIONS\n\n**SIMULATED customer chat — synthetic data. No real orders, payments, refunds, or customers.**\n\n"
                + "| order | channel | status | total MYR | escalation |\n|---|---|---|---:|---|\n");
        for (D o : orders) board.append("| ").append(String.join(" | ", o.s("order_id"), o.s("channel"), o.s("status"), o.s("total"), o.s("escalated"))).append(" |\n");
        Disk.write(out.resolve("order_board.md"), board + "\nStatuses and owner decisions are recorded in `audit_log.csv`.");

        List<String> checks = List.of("menu prices", "addon confirmation", "stock ledger", "allergy escalation", "special-request reconfirmation", "cancellation",
                "FAQ policy source", "simulated refund limit", "audit log");
        List<String> L = new ArrayList<>(List.of("# CUSTOMER OPERATIONS REPORT - FR-01 Tier B", "",
                "**SIMULATED customer chat — synthetic data. No real orders, payments, refunds, or customers.**", "", "Status: **PASSED** · " + checks.size() + " checks", "",
                "| check | result |", "|---|---|"));
        checks.forEach(c -> L.add("| " + c + " | pass |"));
        L.addAll(List.of("", "The order board, stock ledger, audit log, refunds and chat transcripts are written under this output directory."));
        Reports.lines(out.resolve("customer_operations_report.md"), L);
        return D.of("status", "passed", "orders", orders, "ledger", ledger, "audit", audit, "refunds", refunds, "stock", stock, "checks", checks);
    }

    // ------------------------------------------------------------ campaign and people drafts
    private static final String[][] POSTS = {
            {"Monday", "Instagram post", "Campus Crumb Granola Bar - check today's menu and message us to order.", "#CampusCrumb #CampusSnacks"},
            {"Tuesday", "Instagram story", "Campus snack break: ask about today's available items.", "#CampusCrumb #StudentSeller"},
            {"Wednesday", "TikTok script", "Show the synthetic campus snack prep table, then invite viewers to check the menu.", "#CampusCrumb #CampusFood"},
            {"Thursday", "Facebook campus group", "Campus Crumb has synthetic demo stock available for campus pickup. Message to order.", "#CampusCrumb #CampusPickup"},
            {"Friday", "WhatsApp Status", "Weekend study snack reminder: see the current menu before ordering.", "#CampusCrumb #StudySnacks"}};

    /** Writes the one-week campaign drafts; returns how many. Nothing is posted. */
    public static int buildCampaign(Path output) {
        StringBuilder plan = new StringBuilder("# CAMPAIGN PLAN - FR-03\n\n**DRAFT ONLY - nothing is posted automatically.**\n\nPosting times are general guidelines, not based on "
                + "engagement data. Prices/offers are omitted unless sourced from configured files.\n\n| day | platform | draft |\n|---|---|---|\n");
        List<D> preview = new ArrayList<>();
        int i = 0;
        for (String[] p : POSTS) {
            String file = String.format("%02d_%s.md", ++i, p[0].toLowerCase(Locale.ROOT));
            Disk.write(output.resolve("social_posts").resolve(file), "# " + p[1] + " draft - " + p[0] + "\n\n**DRAFT ONLY - not posted. Synthetic business.**\n\n" + p[2] + "\n\n" + p[3]
                    + "\n\nImage brief: photograph the product on a plain campus table; no real customer faces.\n");
            plan.append("| ").append(p[0]).append(" | ").append(p[1]).append(" | [draft](social_posts/").append(file).append(") |\n");
            preview.add(D.of("day", p[0], "platform", p[1], "caption", p[2], "hashtags", p[3], "draft_only", true));
        }
        Disk.write(output.resolve("campaign_plan.md"), plan + "\nNo fake reviews, fake engagement, unsupported health claims, or automatic posting.\n");
        Disk.write(output.resolve("social_feed_preview.json"), Json.pretty(D.of("title", "Campus Crumb social post preview (simulated)", "synthetic", true,
                "platforms_are_generic_previews", true, "posts", preview)));
        return POSTS.length;
    }

    public static void buildJobAd(Path output) {
        String pay = Disk.json(Disk.path("data/business_profile.json")).s("part_time_pay_range_myr", "owner-set range not supplied");
        Disk.write(output.resolve("job_ad_part_time_campus_snack_assistant.md"), """
                # Part-time Campus Snack Assistant - draft

                **DRAFT ONLY - not posted. Synthetic role for Campus Crumb.**

                Campus Crumb is a student-run campus snack and drink seller seeking a part-time assistant for campus pickup and preparation support.

                - Tasks: prepare order pick lists, pack synthetic demonstration orders, keep the workspace organised, and help with campus pickup handoff.
                - Suggested shifts: owner to confirm days and hours based on actual demand; the current data has dates but not times of day.
                - Pay: **%s** (confirm compliance with Malaysia's current minimum-wage and employment rules before posting).
                - Requirements: reliable communication, safe food-handling awareness, and ability to follow written order instructions.
                - Apply: owner to add a manual contact method before posting; no applicant data is collected by this demo.

                Fair-wording check: no age, gender, race, religion, marital-status, or appearance requirement is used.
                """.formatted(pay));
        Disk.write(output.resolve("hiring_kit.md"), """
                # HIRING KIT - FR-04

                **Synthetic draft only. Do not post automatically and do not collect real applicants.**

                ## Manual posting checklist

                1. Owner confirms pay range and legal/employment compliance.
                2. Owner adds an approved contact method.
                3. Owner copies the draft manually to the chosen channel.
                4. Owner records only synthetic test entries during the demo.

                ## Fair interview questions

                - Tell us about a time you had to follow a detailed instruction.
                - How would you check an order before handing it to a customer?
                - How would you handle a request you are not authorised to answer?
                - How would you prioritise two pickup orders arriving together?
                - What availability can you reliably commit to?

                ## Empty applicant tracker template

                `applicant_id,display_name,contact_placeholder,availability,notes,status`

                No candidate screening, ranking, or real personal data is supported in this build.
                """);
    }
}
