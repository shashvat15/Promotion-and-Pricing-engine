package com.aptos.promo.checker;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;

/**
 * Prints PASS/FAIL for each invariant in docs/DETAILED_DESIGN.md "Invariants checked on every harness run",
 * plus claim consistency. Exits 1 if any fails, so a script can gate on it.
 *
 * <pre>../../app/mvnw -q compile exec:java   (env: DB_URL, DB_USER, DB_PASSWORD, BASE_URL, REPLAYS, REPEATS)</pre>
 */
public final class InvariantChecker {

    public static void main(String[] args) throws Exception {
        // The Postgres driver sends the JVM zone to the server; a Windows default like "Asia/Calcutta" is rejected.
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
        String dbUrl = env("DB_URL", "jdbc:postgresql://localhost:5432/promo");
        String base = env("BASE_URL", "http://localhost");
        int replays = Integer.parseInt(env("REPLAYS", "200"));
        int repeats = Integer.parseInt(env("REPEATS", "1000"));

        List<Result> results = new ArrayList<>();
        try (Connection db = DriverManager.getConnection(dbUrl, env("DB_USER", "promo"), env("DB_PASSWORD", "promo"))) {
            results.addAll(new DatabaseChecks(db).run());
            results.addAll(new ApiChecks(base, db).run(replays, repeats));
        }
        System.out.println();
        results.forEach(r -> System.out.println(r.line()));
        long failed = results.stream().filter(r -> !r.passed()).count();
        System.out.printf("%n%s: %d of %d invariants hold%n", failed == 0 ? "ALL PASS" : "FAILED", results.size() - failed, results.size());
        System.exit(failed == 0 ? 0 : 1);
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v;
    }
}
