package com.enterprisebuddy.agent;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;
import com.enterprisebuddy.util.Web;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The agent loop against a local stand-in for the ILMU API. */
class AgentTest {
    private record Canned(int status, String body) {}

    private final Deque<Canned> answers = new ArrayDeque<>();
    private final List<D> requests = new ArrayList<>();
    private HttpServer api;

    @BeforeEach
    void start() throws IOException {
        api = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        api.createContext("/v1/chat/completions", x -> {
            requests.add(Json.obj(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            Canned c = answers.remove();
            byte[] b = c.body().getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(c.status(), b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        api.start();
        System.setProperty("ILMU_API_KEY", "sk-test");
        System.setProperty("ILMU_BASE_URL", "http://127.0.0.1:" + api.getAddress().getPort() + "/v1");
    }

    @AfterEach
    void stop() {
        api.stop(0);
    }

    private static String event(D delta, String finish) {
        return "data: " + Json.dumps(D.of("choices", List.of(D.of("delta", delta, "finish_reason", finish)))) + "\n\n";
    }

    private static Canned say(String text) {
        return new Canned(200, ": hello\n\n" + event(D.of("content", text), null) + event(new D(), "stop") + "data: [DONE]\n\n");
    }

    private static Canned call(String name, String args) {
        int half = args.length() / 2;
        return new Canned(200, event(D.of("tool_calls", List.of(D.of("index", 0, "id", "c1", "function", D.of("name", name, "arguments", args.substring(0, half))))), null)
                + event(D.of("tool_calls", List.of(D.of("index", 0, "function", D.of("arguments", args.substring(half))))), null) + event(new D(), "tool_calls") + "data: [DONE]\n\n");
    }

    private Agent.Outcome run(int turns) {
        try (Ilmu.Job job = new Ilmu.Job(30)) {
            return Agent.run("ilmu-glm-5.3", "rules", "hello", false, turns, job, Agent.SILENT);
        }
    }

    private String lastMessage() {
        return Py.last(requests.get(requests.size() - 1).ds("messages"), 1).get(0).s("content");
    }

    @Test
    void runsToolsAndReturnsTheFinalText() {
        answers.add(call("toolkit", "{\"command\": \"stock\"}"));
        answers.add(say("done"));
        assertEquals("done", run(5).last());
        assertTrue(lastMessage().contains("[evidence] data/output/ops_findings.json"));
    }

    @Test
    void refusesToolsThatChangeThingsOrLeaveTheDataFolder() {
        for (String[] c : new String[][]{{"toolkit", "{\"command\": \"po mark-paid PO-2026-09-30-03\"}"}, {"read_file", "{\"path\": \"data/../.env\"}"}, {"read_file", "{\"path\": \"pom.xml\"}"}, {"read_web_page", "{\"url\": \"https://x.my\"}"}, {"rm", "{}"}}) {
            answers.add(call(c[0], c[1]));
            answers.add(say("ok"));
            run(5);
            assertTrue(lastMessage().startsWith("Permission denied"), c[1] + " → " + lastMessage());
        }
    }

    @Test
    void theLastTurnHasNoTools() {
        answers.add(call("find_files", "{\"pattern\": \"data/sample/*.csv\"}"));
        answers.add(say("final"));
        assertEquals("final", run(2).last());
        assertFalse(requests.get(1).containsKey("tools"));
    }

    @Test
    void retriesTemporaryFailuresButNotAnEmptyBalance() {
        answers.add(new Canned(503, "{\"error\": {\"message\": \"busy\"}}"));
        answers.add(say("hi"));
        assertEquals("hi", Agent.ask("x", 30));
        answers.add(new Canned(402, "{\"error\": {\"message\": \"none\"}}"));
        assertTrue(assertThrows(Ilmu.IlmuError.class, () -> Agent.ask("x", 30)).getMessage().contains("no balance"));
        assertEquals(3, requests.size());
    }

    @Test
    void readsThePlanAndTheAnswer() {
        String text = "Goal: x\nSummary: Pay the **flour** order.\nLet me finish.\n```json\n{\"understanding\": \"a\", \"plan_items\": []}\n```";
        assertEquals("a", Runs.planJson(text).s("understanding"));
        assertEquals("Pay the **flour** order.", Runs.answer(text));
        assertEquals("Done.", Runs.answer("Goal: x\nWorking.\n```json\n{\"plan_items\": []}\n```\nSummary: Done."));
        assertNull(Runs.planJson("no plan here"));
    }

    @Test
    void flagsMoneyThatIsNotInTheData() {
        Run run = new Run();
        run.seen.append("revenue MYR 1,234.50");
        D plan = D.of("totals", D.of("budget_myr", "800.00"));
        assertTrue(Runs.numberCheck(run, plan, "You made RM1234.50 of MYR 800").b("ok"));
        assertEquals(List.of("MYR 9.99"), Runs.numberCheck(run, plan, "It costs MYR 9.99").strs("unmatched"));
    }

    @Test
    void pricesOrdersFromTheMenuOnly() {
        Assistant.Priced p = Assistant.price(List.of(D.of("item", "banana muffins", "qty", 3, "price", 0.01), D.of("item", "pizza", "qty", 1)), "campus-crumb");
        assertEquals("15.00", p.total());
        assertEquals(List.of("pizza"), p.unknown());
    }

    @Test
    void asksAgainForMissingJson() {
        answers.add(say("Summary: Posted!"));
        answers.add(say("{\"app_actions\": [{\"type\": \"create_post\"}]}"));
        try (Ilmu.Job job = new Ilmu.Job(30)) {
            Agent.Outcome out = Agent.run("ilmu-glm-5.3", "rules", "post it", false, 5, job, Agent.SILENT);
            assertNull(Runs.planJson(out.last()));
            assertEquals("create_post", Agent.missingJson("ilmu-glm-5.3", out, "JSON please", job).ds("app_actions").get(0).s("type"));
        }
        assertEquals("json_object", requests.get(1).d("response_format").s("type"));
        assertEquals(List.of("system", "user", "assistant", "user"), requests.get(1).ds("messages").stream().map(m -> m.s("role")).toList());
    }

    @Test
    void museRetriesABusyServerButNotARefusal() throws IOException {
        Deque<Canned> muse = new ArrayDeque<>(List.of(new Canned(503, "{}"), new Canned(200, "{\"data\": [{\"b64_json\": \"UklGRgAAAABXRUJQVlA4IA==\"}]}"), new Canned(401, "{}")));
        api.createContext("/v1/images/generations", x -> {
            x.getRequestBody().readAllBytes();
            Canned c = muse.remove();
            byte[] b = c.body().getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(c.status(), b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        System.setProperty("MUSE_API_KEY", "test");
        System.setProperty("MUSE_BASE_URL", "http://127.0.0.1:" + api.getAddress().getPort() + "/v1");
        try {
            assertEquals(".webp", Muse.draw("a muffin", 30).ext());
            assertTrue(assertThrows(IOException.class, () -> Muse.draw("a muffin", 30)).getMessage().startsWith("HTTP 401"));
            assertTrue(muse.isEmpty());
        } finally {
            System.clearProperty("MUSE_API_KEY");
            System.clearProperty("MUSE_BASE_URL");
        }
    }

    @Test
    void neverFetchesPrivateAddresses() {
        for (String u : List.of("http://127.0.0.1/", "http://localhost:8090/", "http://169.254.169.254/computeMetadata/v1/", "http://10.0.0.1/", "http://[::1]/", "file:///etc/passwd")) {
            assertThrows(IOException.class, () -> Web.requirePublic(URI.create(u)), u);
        }
    }
}
