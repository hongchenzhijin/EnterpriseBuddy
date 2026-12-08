package com.enterprisebuddy;

import com.enterprisebuddy.agent.Ilmu;
import com.enterprisebuddy.arrays.Seq;
import com.enterprisebuddy.server.Server;
import com.enterprisebuddy.shopee.Sim;
import com.enterprisebuddy.toolkit.Toolkit;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Env;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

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
            Toolkit.Out out = Toolkit.run(Seq.of(args).subList(1, args.length));
            System.out.print(out.text());
            System.exit(out.exit());
        }
        int port = Env.num("PORT", 8090);
        Server.boot(Disk.ROOT.resolve(".accounts"));
        Server.start("127.0.0.1", port);
        System.out.println("Enterprise Buddy on http://localhost:" + port + " (AI: " + (Ilmu.ready() ? Ilmu.MODEL : "OFF, set ILMU_API_KEY") + ")");
        Thread.currentThread().join();
    }
}
