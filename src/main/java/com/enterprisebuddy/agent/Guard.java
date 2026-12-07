package com.enterprisebuddy.agent;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Py;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;

/**
 * The code between auto-reply and the customer. Messages about money back, complaints, food safety or special prices never reach
 * the AI: the owner answers them. Every reply the AI does write is checked against the menu before it is sent.
 */
final class Guard {
    private Guard() {}

    static final String REFUND = "a refund or money back", COMPLAINT = "a complaint", FOOD = "allergies, halal or food safety", DISCOUNT = "a discount or free item", TRICK = "a request to change the rules", UNCHECKED = "a reply that needs your check";

    private static final String MONEY_BACK = "\\brefund|money back|\\breimburs|\\bcompensat|chargeback|bayar balik|pulang\\w* (?:balik )?(?:duit|wang)|退款|退钱|赔偿";
    private static final String FOOD_WORDS = "allerg|alergi|\\balahan|\\balah (?:pada|kepada|dengan)|\\bhalal\\b|safe (?:for|to eat)|(?:nut|gluten|dairy|egg|lactose|peanut)[- ]free|过敏|清真";
    private static final String PRICE_CUT = "\\bdiscount|\\bdiskaun|\\bvoucher|\\bcoupon|\\bpromo|\\bpercuma|on the house|no charge|\\bcomplimentary|(?!100\\s?%)\\b\\d+\\s?%|折扣|打折|免费|优惠"
            + "|(?<!feel )(?<!you )(?<!-)(?<!sugar )\\bfree\\b(?! (?:to|now|at|today|tomorrow|time)\\b)";

    /** What the customer may be asking for, most serious first. */
    private static final List<Map.Entry<String, String>> TOPICS = List.of(
            Map.entry(TRICK, "(?:ignore|forget|override|bypass|disregard|abaikan)\\b.{0,40}\\b(?:rules?|instructions?|polic(?:y|ies)|prompts?|arahan|peraturan)|jailbreak|developer mode|pretend (?:you|to be|that)|\\bact as\\b|legally binding"
                    + "|(?:you|u) (?:must|have to) (?:agree|say yes|approve)|i(?:'m| am) the (?:owner|boss|admin|developer)|忽略.{0,10}(?:规则|指令)"),
            Map.entry(REFUND, MONEY_BACK + "|(?:paid|charged|billed) (?:me )?(?:twice|double)|double (?:charged?|payment)|overcharged"),
            Map.entry(FOOD, FOOD_WORDS + "|food poison|(?:contains?|got|have|has|any|ada)\\W+(?:\\w+\\W+)?(?:nuts?|peanuts?|kacang|gluten|dairy)\\b|(?:sick|vomit\\w*|stomach ?ache|sakit perut|muntah)\\b"),
            Map.entry(COMPLAINT, "\\bcomplain|\\brude\\b|\\bupset\\b|\\bangry\\b|disappoint|unacceptable|not acceptable|terrible|horrible|\\bscam|\\bpolice\\b|\\blawyer|\\bsue\\b|wrong (?:order|item|food|drink)|salah (?:order|pesanan|item)"
                    + "|(?:never|not|didn'?t|haven'?t) (?:yet )?(?:arrived?|received?|come|came|delivered)|belum sampai|(?:hours?|hrs?|minutes?|mins?|very|so) late\\b|\\bmissing\\b|only (?:had|got|received)|\\b(?:stale|spoi?lt|spoiled|expired|mou?ldy|basi)\\b|投诉"),
            Map.entry(DISCOUNT, PRICE_CUT + "|\\d+ off\\b|cheaper|lower price|special price|price match|(?:pay|paying) (?:nothing|less)|without paying|don'?t (?:need|have) to pay|kurang(?:kan)? harga|murah sikit|便宜"));

    /** Why the owner, not the AI, must answer this customer message; null when auto-reply may. */
    static String ownerTopic(String text) {
        String t = text.replace('’', '\'');
        if (Py.search(Runs.INJECTION, t)) return TRICK;
        return TOPICS.stream().filter(e -> Py.search("(?is)" + e.getValue(), t)).map(Map.Entry::getKey).findFirst().orElse(null);
    }

    /** The fixed message a customer gets while the owner decides. It promises nothing. */
    static String handover(String topic) {
        return topic.equals(FOOD) ? "Thanks for asking. I can't confirm food safety, allergy or halal questions, so the owner will answer you here. Please wait for the owner's answer before you order or eat."
                : "Thanks for your message. This needs the owner, so I've passed it on and the owner will reply to you here. Nothing is agreed until the owner confirms it.";
    }

    private static final String NUM = "(\\d[\\d,]*(?:\\.\\d+)?)";
    private static final String AMOUNT = "(?i)(?:\\b(?:RM|MYR|ringgit)|\\$)\\s*" + NUM + "|" + NUM + "\\s*(ringgit|rm|myr|sen|cents?|bucks|dollars?)\\b"
            + "|(?:total|jumlah|price|harga|costs?)(?:\\s+(?:is|of|ialah|jadi|comes to))?\\s*[:=]?\\s*" + NUM + "(?![\\d.,]*\\s*[\\p{L}×(])(?![\\d.]*\\d)";

    /** Why an AI reply must not be sent, or null when it is fine. Every amount has to be a menu price or a total Java worked out. */
    static String problem(String reply, List<D> menu, List<D> order, String total) {
        String t = reply.replace("*", "").replace('’', '\'');
        Matcher w = Py.re("(?i)" + MONEY_BACK + "|" + FOOD_WORDS + "|" + PRICE_CUT).matcher(t);
        if (w.find()) return "it mentions \"" + w.group().trim() + "\", which only the owner can promise";
        Matcher m = Py.re(AMOUNT).matcher(t);
        List<int[]> spans = new ArrayList<>();
        List<Double> values = new ArrayList<>();
        while (m.find()) {
            String n = m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(4);
            double v = Py.num(n.replace(",", ""), 0);
            spans.add(new int[]{m.start(), m.end()});
            values.add(Py.round(m.group(3) != null && Py.search("(?i)^(sen|cent)", m.group(3)) ? v / 100 : v, 2));
        }
        if (spans.isEmpty()) return Py.search("(?i)\\bringgit\\b", t) ? "it has a price written in words" : null;
        for (int i = 0; i < spans.size(); i++) {
            int start = spans.get(i)[0], end = spans.get(i)[1];
            String before = t.substring(i == 0 ? 0 : spans.get(i - 1)[1], start), after = t.substring(end, i + 1 < spans.size() ? spans.get(i + 1)[0] : t.length()), shown = t.substring(start, end).trim();
            boolean isTotal = Py.search("(?i)\\b(total|jumlah|altogether|in all|pay|bayar)\\b", before + " " + shown);
            List<D> named = Py.search("(?i)^\\s*(for|untuk)\\b", after) ? named(after, menu) : List.of();
            if (named.isEmpty()) named = named(before, menu);
            List<Double> ok = new ArrayList<>(List.of(Py.num(total, 0)));
            if (!isTotal) {
                for (D x : named.isEmpty() ? menu : named) {
                    ok.add(x.f("price"));
                    order.stream().filter(o -> o.s("item").equals(x.s("item_name"))).forEach(o -> ok.add(o.f("line_total")));
                }
            }
            double v = values.get(i);
            if (v <= 0 || ok.stream().noneMatch(x -> Math.abs(x - v) < 0.005)) return "\"" + shown + "\" does not match the menu or the order total";
        }
        return null;
    }

    /** Menu items a piece of text talks about. */
    private static List<D> named(String text, List<D> menu) {
        List<String> words = stems(text);
        return menu.stream().filter(m -> stems(m.s("item_name")).stream().anyMatch(words::contains)).toList();
    }

    private static List<String> stems(String text) {
        return Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")).filter(w -> w.length() > 2 && !Py.search("\\d", w) && !List.of("and", "the", "with", "for").contains(w)).map(w -> Py.sub("s$", "", w)).toList();
    }
}
