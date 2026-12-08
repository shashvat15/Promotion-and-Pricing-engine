package com.aptos.promo.checker;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Kills a replica with SIGKILL (like kill -9) while k6 drives the system, restarts it, then runs
 * every invariant. Two scenarios:
 * <ol>
 *   <li>200 redemptions of one limited offer by one customer, replica killed mid-burst; clients retry
 *       with the same Idempotency-Key. Exactly one may win, and every redemption must complete.</li>
 *   <li>200 quotes/s for 2 minutes, replica killed at 40 s and restarted at 70 s.</li>
 * </ol>
 * Written in Java so one runner works the same from PowerShell and bash. Run from the repo root,
 * with the stack up: {@code app/mvnw -q -f harness/checker/pom.xml compile exec:java -Dexec.mainClass=com.aptos.promo.checker.ChaosRun}
 */
public final class ChaosRun {

    private static final String VICTIM = "promo-app1-1";
    private static final String K6_IMAGE = "grafana/k6:0.54.0";

    public static void main(String[] args) throws Exception {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
        String k6Dir = Path.of("harness", "k6").toAbsolutePath().toString();

        System.out.println("== Scenario 1: 200 redemptions of one limited offer; " + VICTIM + " killed at 4 s, restarted at 10 s ==");
        Process redemptions = k6(k6Dir, "/scripts/chaos-redemptions.js");
        killAndRestart(4, 6);
        print(redemptions);
        waitHealthy();

        System.out.println("\n== Scenario 2: 200 quotes/s for 2 min; " + VICTIM + " killed at 40 s, restarted at 70 s ==");
        Process load = k6(k6Dir, "/scripts/load.js", "WARMUP=10s", "MEASURE=110s");
        killAndRestart(40, 30);
        print(load);
        waitHealthy();

        System.out.println("\n== Scenario 3: 50 concurrent first visits by one customer (no kill; exercises invariant 3b) ==");
        print(k6(k6Dir, "/scripts/nth-visits.js"));

        System.out.println("\n== Invariants after all scenarios ==");
        InvariantChecker.main(new String[0]);   // prints PASS/FAIL and exits 1 on any failure
    }

    private static Process k6(String k6Dir, String script, String... env) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("docker", "run", "--rm", "--network", "promo_default",
                "-v", k6Dir + ":/scripts"));
        for (String e : env) {
            cmd.add("-e");
            cmd.add(e);
        }
        cmd.addAll(List.of(K6_IMAGE, "run", "--quiet", script));
        return new ProcessBuilder(cmd).redirectErrorStream(true).start();
    }

    private static void killAndRestart(int killAfterSeconds, int downSeconds) throws Exception {
        TimeUnit.SECONDS.sleep(killAfterSeconds);
        docker("kill", VICTIM);                    // SIGKILL: no shutdown hooks, in-flight transactions just die
        System.out.println("  killed " + VICTIM);
        TimeUnit.SECONDS.sleep(downSeconds);
        docker("start", VICTIM);
        System.out.println("  restarted " + VICTIM);
    }

    private static void waitHealthy() throws Exception {
        for (int i = 0; i < 90; i++) {
            if ("healthy".equals(docker("inspect", "-f", "{{.State.Health.Status}}", VICTIM).strip())) {
                System.out.println("  " + VICTIM + " healthy again");
                return;
            }
            TimeUnit.SECONDS.sleep(2);
        }
        throw new IllegalStateException(VICTIM + " did not become healthy after restart");
    }

    private static String docker(String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("docker"));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        p.waitFor();
        return out;
    }

    /** Waits for k6 and prints its summary (k6 exits non-zero when a threshold fails; the summary says which). */
    private static void print(Process k6) throws Exception {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(k6.getInputStream(), StandardCharsets.UTF_8))) {
            r.lines().filter(l -> !l.isBlank()).forEach(l -> System.out.println("  " + l.strip()));
        }
        k6.waitFor();
    }
}
