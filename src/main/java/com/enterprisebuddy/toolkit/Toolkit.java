package com.enterprisebuddy.toolkit;

import com.enterprisebuddy.console.AppData;
import com.enterprisebuddy.shopee.ShopAgent;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static com.enterprisebuddy.util.Py.f2;

/**
 * The Enterprise Buddy toolkit: every number the agent may quote comes from one of these deterministic commands.
 * The AI can run only READ_ONLY commands; APPROVAL commands run only after the owner approves a plan step.
 * Nothing here posts, pays or contacts anybody for real.
 */
public final class Toolkit {
    private Toolkit() {}

    public record Out(int exit, String text) {}

    /** Commands the AI may run by itself; a trailing * allows arguments. */
    private static final List<String> READ_ONLY = List.of("brief", "stock", "po list", "verify", "techcheck", "prices", "suppliers *", "faq *", "market *", "nearby *",
            "appdata *", "guide *", "scrape *", "shopee-report *");

    /** Commands that run only after approval, each argument checked against its pattern. */
    private static final List<List<String>> APPROVAL = List.of(List.of("po", "mark-paid", "PO-[\\w-]+"), List.of("po", "mark-received", "PO-[\\w-]+"), List.of("po", "draft"),
            List.of("order", ".{1,300}"), List.of("campaign", "[\\w ()-]{1,60}"), List.of("jobad"), List.of("marketplace"), List.of("reviews"), List.of("techcheck"), List.of("verify"),
            List.of("faq", ".{1,300}"), List.of("suppliers", "[\\w ()-]{1,60}"), List.of("shopee-approve", "SP[0-9a-f]{8}"));

    private static final D DEPARTMENTS = D.of("brief", "Reporting", "stock", "Operations", "suppliers", "Operations", "po", "Operations", "order", "Customer Operations",
            "faq", "Customer Support", "refund", "Customer Operations", "market", "Strategy", "verify", "Verifier", "techcheck", "Technology", "campaign", "Marketing", "jobad", "People",
            "marketplace", "Marketplace", "reviews", "Customer Support", "nearby", "Strategy", "guide", "Guides", "scrape", "Operations", "prices", "Operations", "appdata", "Enterprise Buddy app",
            "shopee-report", "Shopee", "shopee-approve", "Shopee");

    public static String department(String command) {
        return DEPARTMENTS.s(command, "Toolkit");
    }

    public static boolean readOnly(List<String> argv) {
        String line = String.join(" ", argv);
        return READ_ONLY.stream().anyMatch(p -> p.endsWith("*") ? (line + " ").startsWith(p.substring(0, p.length() - 1)) : line.equals(p));
    }

    public static boolean approvable(List<String> argv) {
        return APPROVAL.stream().anyMatch(p -> {
            if (p.size() != argv.size()) return false;
            for (int i = 0; i < p.size(); i++) if (!Py.full(p.get(i), argv.get(i))) return false;
            return true;
        });
    }

    /** Splits a command line like a shell does: quotes group words, a backslash escapes outside single quotes. */
    public static List<String> split(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = null;
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            boolean escape = c == '\\' && quote != '\'' && i + 1 < line.length() && (quote == 0 || "\"\\".indexOf(line.charAt(i + 1)) >= 0);
            if (escape) {
                cur = cur == null ? new StringBuilder() : cur;
                cur.append(line.charAt(++i));
            } else if (quote != 0) {
                if (c == quote) quote = 0;
                else cur.append(c);
            } else if (c == '"' || c == '\'') {
                quote = c;
                cur = cur == null ? new StringBuilder() : cur;
            } else if (Character.isWhitespace(c)) {
                if (cur != null) out.add(cur.toString());
                cur = null;
            } else {
                cur = cur == null ? new StringBuilder() : cur;
                cur.append(c);
            }
        }
        if (quote != 0) throw new IllegalArgumentException("unparseable (No closing quotation)");
        if (cur != null) out.add(cur.toString());
        return out;
    }

    public static String join(List<String> argv) {
        return argv.stream().map(a -> Py.full("[\\w@%+=:,./-]+", a) ? a : "\"" + a.replace("\\", "\\\\").replace("\"", "\\\"") + "\"").collect(Collectors.joining(" "));
    }

    /** Runs one command. Exit codes: 0 done, 1 failed, 2 blocked or wrong usage. */
    public static Out run(List<String> argv) {
        Call c = new Call();
        int exit;
        try {
            exit = argv.isEmpty() ? c.usage("a command is required") : c.dispatch(argv.get(0), argv.subList(1, argv.size()));
        } catch (RuntimeException e) {
            c.print("[blocked] " + Py.msg(e));
            exit = e instanceof IllegalArgumentException ? 2 : 1;
        }
        return new Out(exit, c.out.toString());
    }

    private static Path output(String name) {
        return Disk.path("data/output/" + name);
    }

    /** One command in progress and what it has printed. */
    private static final class Call {
        final StringBuilder out = new StringBuilder();

        void print(String s) {
            out.append(s).append('\n');
        }

        void announce(String department, String why) {
            print("[department: " + department + "] " + why);
        }

        int evidence(String rel, String summary) {
            print("[result] " + summary);
            print("[evidence] " + rel);
            return 0;
        }

        int usage(String why) {
            print("usage: brief | stock | suppliers MATERIAL | po list|draft|mark-paid|mark-received [PO] | order MESSAGE | faq QUESTION | refund ORDER AMOUNT | marketplace | reviews | campaign PRODUCT"
                    + " | jobad | market QUESTION | techcheck | verify | nearby PLACE [--kind competitors|suppliers] [--radius 2000] | scrape [URL] [--material M] | guide TOPIC | prices | full"
                    + " | shopee-report [orders|products|reviews|service|sales] | shopee-approve ID | appdata NAME [--business ID]");
            print("error: " + why);
            return 2;
        }

        int dispatch(String cmd, List<String> rest) {
            D opt = new D();
            List<String> a = new ArrayList<>();
            List<String> known = switch (cmd) {
                case "nearby" -> List.of("kind", "radius");
                case "scrape" -> List.of("material");
                case "appdata" -> List.of("business");
                default -> List.of();
            };
            for (int i = 0; i < rest.size(); i++) {
                String w = rest.get(i), name = w.startsWith("--") ? w.substring(2).split("=", 2)[0] : "";
                if (!known.contains(name)) a.add(w);
                else if (w.contains("=")) opt.put(name, w.substring(w.indexOf('=') + 1));
                else if (i + 1 < rest.size()) opt.put(name, rest.get(++i));
                else return usage("--" + name + " needs a value");
            }
            int need = switch (cmd) {
                case "suppliers", "po", "order", "faq", "campaign", "market", "nearby", "guide", "shopee-approve", "appdata" -> 1;
                case "refund" -> 2;
                default -> 0;
            };
            int max = need + (List.of("po", "scrape", "shopee-report").contains(cmd) ? 1 : 0);
            if (a.size() < need || a.size() > max) return usage(a.size() < need ? cmd + " needs more arguments" : "unrecognized arguments: " + String.join(" ", a.subList(max, a.size())));
            String x = a.isEmpty() ? "" : a.get(0);
            return switch (cmd) {
                case "brief" -> {
                    announce("Reporting", "Read the latest verified daily brief to identify what needs owner attention.");
                    evidence("data/output/daily_brief.md", "latest daily brief is available");
                    print(Disk.text(output("daily_brief.md")));
                    yield 0;
                }
                case "stock" -> stock();
                case "suppliers" -> suppliers(x);
                case "po" -> po(x, a.size() > 1 ? a.get(1) : "");
                case "order" -> {
                    announce("Customer Operations", "Parse the synthetic customer message against menu.csv; prices and totals come from configured files.");
                    D r = CustomerOps.handleOrderMessage(Disk.path("data/sample"), output("customer_demo"), x).d("result");
                    evidence("data/output/customer_demo/chat_request_latest.json", "order request status: " + r.s("status"));
                    print(Json.pretty(r));
                    yield 0;
                }
                case "faq" -> {
                    announce("Customer Support", "Answer only from business_policies.md; escalate if the question is unsafe or ambiguous.");
                    print(CustomerOps.faqAnswer(x));
                    yield evidence("data/sample/business_policies.md", "FAQ answer sourced from configured policy file");
                }
                case "refund" -> {
                    announce("Transaction & Permission Controls", "Evaluate the simulated refund against the owner limit; never issue real money.");
                    D r = CustomerOps.simulateRefund(Disk.path("data/output"), x, a.get(1));
                    print(Json.pretty(r));
                    yield evidence("data/output/refunds_cli.jsonl", "refund decision: " + r.s("status"));
                }
                case "marketplace" -> {
                    announce("Marketplace Seller Operations", "Process synthetic marketplace inbox files, recompute totals, update status and fulfilment outputs.");
                    D r = Marketplace.processInbox();
                    yield evidence("data/output/marketplace_status", "processed " + r.l("processed").size() + " inbox order(s); status " + r.s("status"));
                }
                case "reviews" -> {
                    announce("Customer Support / Verifier", "Read completed synthetic reviews and produce exact-quote evidence with owner escalations.");
                    Marketplace.writeReviewSummary();
                    yield evidence("data/output/review_summary.md", "review summary refreshed");
                }
                case "campaign" -> {
                    announce("Sales & Marketing", "Build an unsent one-week campaign draft for " + x + "; do not post automatically.");
                    yield evidence("data/output/campaign_plan.md", "campaign planner wrote " + CustomerOps.buildCampaign(Disk.path("data/output")) + " draft post(s)");
                }
                case "jobad" -> {
                    announce("People", "Create a synthetic job ad and hiring kit from the owner-set pay range; do not post or collect applicants.");
                    CustomerOps.buildJobAd(Disk.path("data/output"));
                    yield evidence("data/output/job_ad_part_time_campus_snack_assistant.md", "job ad and hiring kit written");
                }
                case "market" -> market(x);
                case "techcheck" -> {
                    announce("Technology", "Run the read-only health check and append a timestamped result.");
                    D r = Checks.techCheck();
                    Checks.writeTech(Disk.path("data/output"), r, "interactive-techcheck");
                    yield evidence("data/output/tech_health_report.md", "Technology status " + r.s("status") + " (" + Json.dumps(r.get("counts")) + ")");
                }
                case "verify" -> {
                    announce("Verifier", "Read the latest verification report; if new numbers are needed, rerun the deterministic pipeline.");
                    evidence("data/output/verification_report.md", "latest verification report read");
                    print(Disk.text(output("verification_report.md")));
                    yield 0;
                }
                case "nearby" -> nearby(x, opt.s("kind", "competitors"), opt.s("radius", "2000"));
                case "scrape" -> x.isEmpty() ? scrapeAll(opt.b("material") ? opt.s("material") : null) : scrapeOne(x);
                case "guide" -> guide(x);
                case "prices" -> prices();
                case "full" -> engine(List.of("po", "tech", "customer-demo", "marketplace", "campaign", "people"), "Run the full Enterprise Buddy pipeline for the owner's request.");
                case "shopee-report" -> shopeeReport(x);
                case "shopee-approve" -> {
                    D p = ShopAgent.decide(x, true, new D(), "owner via chat");
                    print("[result] " + p.s("title") + " — " + p.s("status") + ": " + p.s("result"));
                    print("[evidence] data/shopee/agent.json");
                    yield p.s("status").equals("executed") ? 0 : 1;
                }
                case "appdata" -> appdata(x, opt.s("business", "campus-crumb"));
                default -> usage("invalid command: " + cmd);
            };
        }

        int engine(List<String> options, String goal) {
            announce("Orchestrator", "Run the deterministic pipeline because the request needs refreshed verified outputs.");
            int code = Pipeline.run(Disk.path("data/sample"), Disk.path("data/output"), options, goal, out);
            evidence("data/output/run_log.jsonl", "pipeline exit code " + code);
            return code;
        }

        int stock() {
            announce("Operations", "Read stock and replenishment findings to identify low-stock, stale-count, and overstock cases.");
            D rows = Disk.json(output("ops_findings.json")).d("stock_and_replenishment");
            for (String pid : rows.keySet()) {
                D r = rows.d(pid);
                print(String.join(" ", pid, r.s("product_name"), "stock", Py.str(r.get("stock_on_hand")), "replenishment", Py.str(r.get("replenishment_units")), Py.str(r.get("replenishment_note"))));
            }
            return evidence("data/output/ops_findings.json", "stock and replenishment findings read");
        }

        int suppliers(String material) {
            announce("Operations", "Read scored supplier evidence for " + material + " from the saved research.");
            List<D> rows = Disk.csv(output("supplier_research.csv")).stream().filter(r -> r.s("material_name").equalsIgnoreCase(material)).sorted(Comparator.comparing((D r) -> r.s("rank"))).toList();
            if (rows.isEmpty()) {
                print("No saved supplier rows for " + material + "; obtain live quotations and save them before scoring.");
                return 2;
            }
            String rel = "data/output/supplier_" + Py.strip(Py.sub("[^a-z0-9]+", "_", material.toLowerCase(Locale.ROOT)), "_") + ".md";
            List<String> lines = new ArrayList<>(List.of("# Supplier check — " + material, "", "Source-backed rows from the latest deterministic score; no price was invented.", "",
                    "| supplier | score | rank | available | material match | recommended | source |", "|---|---:|---:|---|---|---|---|"));
            for (D r : rows) {
                lines.add("| " + r.s("supplier_name") + " | " + r.s("score", "not comparable") + " | " + r.s("rank") + " | " + r.s("available", "not stated") + " | " + r.s("material_match", "not stated") + " | "
                        + r.s("recommended") + " | [" + r.s("source_url") + "](" + r.s("source_url") + ") |");
                lines.add("\n**Breakdown:** " + r.s("score_breakdown") + "\n\n**Notes:** " + r.s("notes") + "\n");
                print("- " + r.s("supplier_name") + " | score " + r.s("score", "not comparable") + " | recommended " + r.s("recommended") + " | listed MYR " + r.s("listed_price", "?") + " per " + r.s("price_unit", "pack") + " | " + r.s("source_url"));
            }
            Disk.write(Disk.path(rel), String.join("\n", lines) + "\n");
            return evidence(rel, rows.size() + " supplier row(s) scored for " + material);
        }

        int po(String action, String id) {
            switch (action) {
                case "list" -> {
                    announce("Operations", "Read purchase orders and their deterministic totals; nothing is paid or ordered.");
                    D doc = Disk.json(output("purchase_orders.json"));
                    List<D> pos = doc.ds("purchase_orders");
                    double used = pos.stream().filter(p -> List.of("paid", "received").contains(p.s("status"))).mapToDouble(p -> p.f("total")).sum();
                    for (D p : pos) {
                        String mats = p.ds("lines").stream().map(l -> l.s("material") + " x" + l.s("packs") + " (" + l.s("pack_size") + ")").collect(Collectors.joining(", "));
                        TreeSet<String> why = new TreeSet<>();
                        p.ds("lines").forEach(l -> why.addAll(l.strs("review_reasons")));
                        boolean review = p.ds("lines").stream().anyMatch(l -> l.b("needs_review"));
                        print(p.s("order_id") + " | " + p.s("status") + " | " + p.s("supplier_name") + " | total MYR " + p.s("total") + " | " + mats + (p.b("over_budget") ? " | OVER BUDGET" : "")
                                + (review ? "; needs review: " + String.join(", ", why) : ""));
                    }
                    for (Object r : doc.l("not_ordered")) print("not ordered: " + (r instanceof String s ? s : Json.dumps(r)));
                    double budget = pos.isEmpty() ? 0 : pos.get(0).f("purchasing_budget");
                    print("purchasing budget MYR " + f2(budget) + "; already paid MYR " + f2(used) + "; remaining MYR " + f2(budget - used));
                    return evidence("data/output/purchase_orders.json", "purchase orders listed");
                }
                case "draft" -> {
                    return engine(List.of("po", "tech"), "Prepare draft purchase orders and verify them.");
                }
                case "mark-paid" -> {
                    announce("Owner / Transaction Controls", "Record the owner's simulated payment decision; no real money moves.");
                    Purchasing.markPaid(Disk.path("data/output"), id);
                    return evidence("data/output/purchase_orders.json", id + " marked paid (simulated)");
                }
                case "mark-received" -> {
                    announce("Operations", "Record receipt of a paid PO, append raw-material stock, and refresh the derived stock view.");
                    D p = Purchasing.markReceived(Disk.path("data/output"), id);
                    evidence("data/output/purchase_stock_ledger.csv", id + " marked received; " + p.l("lines").size() + " material line(s) added");
                    return evidence("data/output/current_stock.csv", "derived current stock refreshed without editing data/sample/inventory.csv");
                }
                default -> {
                    return usage("po needs list, draft, mark-paid or mark-received");
                }
            }
        }

        int market(String question) {
            announce("Strategy", "Record the focused market question and require source-backed research before stating a conclusion.");
            String q = question.toLowerCase(Locale.ROOT);
            boolean broad = List.of("start a", "what do i need", "feasibility", "business plan").stream().anyMatch(q::contains);
            Disk.write(output("market_question_latest.json"), Json.pretty(D.of("question", question, "status",
                    broad ? "out_of_scope_full_feasibility_requires_owner_questions_and_source_research" : "needs_source_backed_research", "synthetic", true)));
            if (broad) print("This request is broader than Enterprise Buddy's built one-question market check. I can record it and prepare a source-backed feasibility plan, but I will not invent market size, rent, legal requirements, demand, or startup costs.");
            return evidence("data/output/market_question_latest.json", "market question recorded; no unsupported conclusion invented");
        }

        int nearby(String place, String kind, String radiusText) {
            if (!List.of("competitors", "suppliers").contains(kind)) return usage("--kind must be competitors or suppliers");
            int radius = Math.max(100, Math.min(Py.intg(radiusText), 5000));
            announce("Strategy", "Look up real " + kind + " near '" + place + "' on OpenStreetMap for market investigation.");
            D res = Places.nearby(place, kind, radius);
            if (res.b("error")) {
                print("[blocked] " + res.s("error"));
                return 2;
            }
            print(res.s("count") + " " + kind + " within " + radius + " m of " + res.d("center").s("name"));
            print("by category: " + res.d("by_category").entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).collect(Collectors.joining(", ")));
            print("independent (no chain brand): " + res.s("independent_count"));
            for (D p : Py.first(res.ds("places"), 15)) {
                print("- " + p.s("name") + " | " + p.s("category") + " | " + p.s("distance_m") + " m | " + p.s("address", "address not on map") + (p.b("opening_hours") ? " | hours " + p.s("opening_hours") : ""));
            }
            return evidence(Disk.rel(Places.cacheFile(place, kind, radius)), res.s("count") + " real places from OpenStreetMap");
        }

        int scrapeOne(String url) {
            announce("Operations", "Read one public product page: image, item name, listed price, online/offline ordering signals.");
            D r = Scraper.scrape(url), shown = new D(r);
            shown.remove("evidence");
            shown.remove("image_candidates");
            print(Json.pretty(shown));
            print("signals: " + Json.dumps(r.d("evidence")));
            if (!r.b("ok")) return 2;
            String rel = "data/output/scraped/" + Py.sha1(url).substring(0, 12) + ".json";
            Disk.write(Disk.path(rel), Json.pretty(r));
            return evidence(rel, "listing saved for this business");
        }

        int scrapeAll(String material) {
            announce("Operations", "Refresh every saved supplier page: image, item name, current listed price, online/offline ordering.");
            D doc = Scraper.scrapeSuppliers(material);
            List<D> changed = doc.ds("listings").stream().filter(Call::priceChanged).toList();
            print(doc.s("scraped_ok") + " of " + doc.s("pages") + " supplier pages read; " + changed.size() + " listed price(s) changed since research");
            for (D l : changed) print("- price changed: " + l.s("material") + " / " + l.s("supplier") + ": saved MYR " + l.s("saved_price") + " -> now MYR " + l.s("listed_price_now"));
            return evidence("data/output/supplier_listings.json", "supplier listings refreshed");
        }

        private static boolean priceChanged(D l) {
            return l.b("listed_price_now") && l.b("saved_price") && !l.s("price_method").contains("unconfirmed") && l.f("listed_price_now") != l.f("saved_price");
        }

        int prices() {
            announce("Operations", "Compare current listed supplier prices with the researched prices (no web fetch; unconfirmed prices ignored).");
            if (!Disk.exists(output("supplier_listings.json"))) {
                print("No supplier listings yet — run: scrape");
                return 2;
            }
            D doc = Disk.json(output("supplier_listings.json"));
            List<D> changed = doc.ds("listings").stream().filter(Call::priceChanged).toList();
            for (D l : changed) {
                double now = l.f("listed_price_now"), saved = l.f("saved_price");
                print("- " + l.s("material") + " — " + l.s("supplier") + ": MYR " + f2(saved) + " -> MYR " + f2(now) + " (" + (now < saved ? "cheaper" : "dearer") + ", per " + l.s("price_unit", "pack") + ")");
            }
            print(changed.size() + " confirmed price change(s) since research; listings read " + doc.s("generated_at"));
            return evidence("data/output/supplier_listings.json", changed.size() + " confirmed price change(s)");
        }

        int guide(String subject) {
            announce("Guides", "Find the how-to guide for '" + subject + "' (where to go, steps, what to prepare, official links).");
            List<D> all = Disk.json(Disk.path("data/guides/guides.json")).ds("guides");
            String topic = subject.toLowerCase(Locale.ROOT);
            List<D> hits = all.stream().filter(g -> g.s("id").equals(topic) || g.strs("keywords").stream().anyMatch(topic::contains) || g.s("title").toLowerCase(Locale.ROOT).contains(topic)).toList();
            if (hits.isEmpty()) {
                print("No saved guide matches; research official sources and label the answer 'general advice — not verified by Enterprise Buddy tools'.");
                print("Available: " + all.stream().map(g -> g.s("id")).collect(Collectors.joining(", ")));
                return 2;
            }
            for (D g : hits) {
                print("## " + g.s("title") + " [guide_id: " + g.s("id") + "]");
                print("Who: " + g.s("who_needs_it"));
                for (D w : g.ds("where")) print("Where (" + w.s("mode") + "): " + w.s("name") + " " + w.s("url"));
                print("Prepare: " + String.join("; ", g.strs("prepare")));
                print("Cost: " + g.s("cost") + " | Time: " + g.s("time"));
            }
            return evidence("data/guides/guides.json", hits.size() + " guide(s) matched");
        }

        int shopeeReport(String module) {
            if (!module.isEmpty() && !module.equals("all") && !ShopAgent.isModule(module)) return usage("shopee-report module must be orders, products, reviews, service or sales");
            boolean all = module.isEmpty() || module.equals("all");
            announce("Shopee", "Analyse the connected Shopee shop" + (all ? " (all five modules)" : " (" + module + ")") + " from live marketplace data.");
            print(ShopAgent.brief(all ? null : module));
            return 0;
        }

        int appdata(String name, String bid) {
            if (name.equals("summary")) {
                print(AppData.snapshot(bid));
                return 0;
            }
            D d = AppData.dataset(bid, name);
            print(d.s("title") + " — " + bid + " (as of " + d.s("as_of") + ")" + (d.b("note") ? " — " + d.s("note") : ""));
            List<?> cols = d.l("columns");
            if (!cols.isEmpty()) {
                print(cols.stream().map(c -> Py.str(((List<?>) c).get(1))).collect(Collectors.joining(" | ")));
                for (D r : Py.first(d.ds("rows"), 80)) print(cols.stream().map(c -> r.s(Py.str(((List<?>) c).get(0)))).collect(Collectors.joining(" | ")));
            }
            print("[dataset] " + name + " — show it in chat with app_actions: {\"type\": \"show\", \"dataset\": \"" + name + "\"}");
            return 0;
        }
    }
}
