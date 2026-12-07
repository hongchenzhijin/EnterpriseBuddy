package com.enterprisebuddy;

import com.enterprisebuddy.agent.Ilmu;
import com.enterprisebuddy.server.Server;
import com.enterprisebuddy.server.StateSync;
import com.enterprisebuddy.shopee.Sim;
import com.enterprisebuddy.toolkit.Toolkit;
import com.enterprisebuddy.util.Env;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * java -jar target/enterprise-buddy.jar              the web app on http://127.0.0.1:8090
 * java -jar target/enterprise-buddy.jar cli po list  one toolkit command
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(System.err, true, StandardCharsets.UTF_8));
        if (args.length > 0 && args[0].equals("cli")) {
            Sim.install(false);
            Toolkit.Out out = Toolkit.run(List.of(args).subList(1, args.length));
            System.out.print(out.text());
            System.exit(out.exit());
        }
        boolean cloud = !Env.get("K_SERVICE").isEmpty();  // set by Cloud Run
        String keep = Env.get("DATA_DIR");
        if (cloud || !keep.isEmpty()) new StateSync(Files.createTempDirectory("enterprise-buddy"), keep.isEmpty() ? null : Path.of(keep)).start();
        String host = Env.get("ENTERPRISE_BUDDY_HOST", cloud ? "0.0.0.0" : "127.0.0.1");
        int port = Env.num("PORT", 8090);
        Server.boot();
        Server.start(host, port);
        boolean login = !Env.get("ENTERPRISE_BUDDY_PASSWORD").isEmpty();
        if (!login && !host.equals("127.0.0.1")) System.out.println("WARNING: public without ENTERPRISE_BUDDY_PASSWORD: anyone with the address can use the agent and spend your ILMU balance.");
        System.out.println("Enterprise Buddy on http://" + host + ":" + port + " (AI: " + (Ilmu.ready() ? Ilmu.MODEL : "OFF, set ILMU_API_KEY") + "; password " + (login ? "on" : "off") + ")");
        Thread.currentThread().join();
    }
}
