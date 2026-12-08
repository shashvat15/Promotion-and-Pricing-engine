package com.aptos.promo.checker;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs the concurrency scenarios as if the two replicas were separate machines: clocks 5 hours apart
 * and one replica reaching Postgres over a slower, jittery network. Then runs every invariant.
 *
 * <p>Needs the stack started with the overlay:
 * {@code docker compose -f docker-compose.yml -f harness/docker-compose.distributed.yml up --build -d}.
 * Run from the repo root:
 * {@code app/mvnw -q -f harness/checker/pom.xml compile exec:java -Dexec.mainClass=com.aptos.promo.checker.DistributedRun}
 *
 * <p>Before the scenarios it proves the conditions are really in place (each JVM's clock, read from
 * its own HTTP Date header, and app2's connections coming from Toxiproxy), so it cannot pass vacuously.
 */
public final class DistributedRun {

    private static final String K6_IMAGE = "grafana/k6:0.54.0";
    private static final String TOXIPROXY = "http://localhost:8474";
    private static final int LATENCY_MS = 10;   // each way, so about 20 ms per round trip
    private static final int JITTER_MS = 5;
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    public static void main(String[] args) throws Exception {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
        String k6Dir = Path.of("harness", "k6").toAbsolutePath().toString();

        System.out.println("== Conditions ==");
        Duration skew1 = clockOffset("promo-app1-1");
        Duration skew2 = clockOffset("promo-app2-1");
        require(Math.abs(skew1.toMinutes() + 120) <= 5, "app1's clock should be about 2 h behind, but is " + skew1);
        require(Math.abs(skew2.toMinutes() - 180) <= 5, "app2's clock should be about 3 h ahead, but is " + skew2);
        System.out.printf("  clock skew: app1 %s, app2 %s (from each JVM's HTTP Date header; %d h apart)%n",
                hours(skew1), hours(skew2), Math.round(skew2.minus(skew1).toMinutes() / 60.0));

        addLatency();
        int viaProxy = app2ConnectionsThroughToxiproxy();
        require(viaProxy > 0, "no database connections come from Toxiproxy; is app2 using DB_URL=toxiproxy?");
        System.out.printf("  network: app2 -> Postgres through Toxiproxy, %d ms +/- %d ms each way (%d connections)%n",
                LATENCY_MS, JITTER_MS, viaProxy);

        List<String> failed = new ArrayList<>();
        scenario(failed, k6Dir, "Scenario 1: 200 concurrent redemptions of one once-per-30-days offer", "/scripts/redemptions.js");
        scenario(failed, k6Dir, "Scenario 2: publish a new version in the middle of 200 quotes/s", "/scripts/midload.js");
        scenario(failed, k6Dir, "Scenario 3: 50 concurrent first visits by one customer", "/scripts/nth-visits.js");

        if (!failed.isEmpty()) {
            System.out.println("\nFAILED scenarios: " + failed);
        }
        System.out.println("\n== Invariants after all scenarios ==");
        if (failed.isEmpty()) {
            InvariantChecker.main(new String[0]);   // prints PASS/FAIL and exits 1 on any failure
        } else {
            try {
                InvariantChecker.main(new String[0]);
            } finally {
                System.exit(1);
            }
        }
    }

    /** The JVM's wall clock minus the host's, read from the Date header Tomcat sets from the JVM clock. */
    private static Duration clockOffset(String container) throws Exception {
        String headers = run("docker", "exec", container, "curl", "-sI", "http://localhost:8080/actuator/health/readiness");
        Instant hostNow = Instant.now();
        String date = headers.lines().filter(l -> l.regionMatches(true, 0, "Date:", 0, 5)).findFirst()
                .orElseThrow(() -> new IllegalStateException(container + " sent no Date header:\n" + headers))
                .substring(5).strip();
        Instant jvmNow = ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        return Duration.between(hostNow, jvmNow);
    }

    private static void addLatency() throws Exception {
        for (String stream : List.of("upstream", "downstream")) {
            String name = "latency_" + stream;
            HTTP.send(HttpRequest.newBuilder(URI.create(TOXIPROXY + "/proxies/postgres/toxics/" + name)).DELETE().build(),
                    HttpResponse.BodyHandlers.discarding());
            String body = """
                    {"name": "%s", "type": "latency", "stream": "%s", "attributes": {"latency": %d, "jitter": %d}}"""
                    .formatted(name, stream, LATENCY_MS, JITTER_MS);
            HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(TOXIPROXY + "/proxies/postgres/toxics"))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                    HttpResponse.BodyHandlers.ofString());
            require(r.statusCode() == 200, "Toxiproxy refused the latency toxic: " + r.body());
        }
    }

    private static int app2ConnectionsThroughToxiproxy() throws Exception {
        String ip = run("docker", "inspect", "-f", "{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}",
                "promo-toxiproxy-1").strip();
        String count = run("docker", "exec", "promo-postgres-1", "psql", "-U", "promo", "-d", "promo", "-Atc",
                "SELECT count(*) FROM pg_stat_activity WHERE client_addr = '" + ip + "'::inet").strip();
        return Integer.parseInt(count);
    }

    private static void scenario(List<String> failed, String k6Dir, String title, String script) throws Exception {
        System.out.println("\n== " + title + " ==");
        Process k6 = new ProcessBuilder("docker", "run", "--rm", "--network", "promo_default",
                "-v", k6Dir + ":/scripts", K6_IMAGE, "run", "--quiet", script).redirectErrorStream(true).start();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(k6.getInputStream(), StandardCharsets.UTF_8))) {
            r.lines().filter(l -> !l.isBlank()).forEach(l -> System.out.println("  " + l.strip()));
        }
        if (k6.waitFor() != 0) {
            failed.add(script);
        }
    }

    private static String hours(Duration d) {
        return String.format("%+.1f h", d.toMinutes() / 60.0);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            System.out.println("FAIL  " + message);
            System.exit(1);
        }
    }

    private static String run(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        p.waitFor();
        return out;
    }
}
