package com.aptos.promo.checker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Invariants that need the running system: replay and repeated pricing, through the load balancer. */
final class ApiChecks {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http = HttpClient.newHttpClient();
    private final String base;
    private final Connection db;

    ApiChecks(String base, Connection db) {
        this.base = base;
        this.db = db;
    }

    List<Result> run(int replays, int repeats) throws Exception {
        return List.of(replay(replays), repeat(repeats));
    }

    /** 5. Replaying stored quotes yields the same result_sha256 (random sample across all versions). */
    private Result replay(int n) throws Exception {
        List<String> ids = new ArrayList<>();
        try (Statement s = db.createStatement();
             ResultSet rs = s.executeQuery("SELECT quote_id::text FROM quote ORDER BY random() LIMIT " + n)) {
            while (rs.next()) {
                ids.add(rs.getString(1));
            }
        }
        long mismatches = 0;
        for (String id : ids) {
            JsonNode r = get("/quotes/" + id + "/replay");
            if (!r.path("match").asBoolean(false)) {
                mismatches++;
            }
        }
        return new Result("5. Replaying a stored quote reproduces its result_sha256", ids.size(), mismatches, "random sample");
    }

    /** 6. Pricing the same cart many times through both replicas yields one distinct result and trace. */
    private Result repeat(int n) throws Exception {
        String cart = """
                {"customerId": "checker-same-cart", "branchId": "checker", "currency": "INR", "lines": [
                  {"sku": "sku-0001", "category": "cat-01", "unitPriceMinor": 12000, "quantity": 2},
                  {"sku": "sku-0051", "category": "cat-01", "unitPriceMinor": 8000, "quantity": 1},
                  {"sku": "sku-0002", "category": "cat-02", "unitPriceMinor": 30000, "quantity": 3},
                  {"sku": "sku-0102", "category": "cat-02", "unitPriceMinor": 4500, "quantity": 2}]}""";
        Set<String> distinct = new TreeSet<>();
        Set<String> replicas = new TreeSet<>();
        for (int i = 0; i < n; i++) {
            HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(base + "/quotes"))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(cart)).build(),
                    HttpResponse.BodyHandlers.ofString());
            JsonNode q = JSON.readTree(res.body());
            // Everything except the per-request quote id must be identical.
            distinct.add(q.get("version") + "|" + q.get("totalMinor") + "|" + q.get("lines") + "|" + q.get("trace"));
            res.headers().firstValue("X-Upstream").ifPresent(replicas::add);
        }
        return new Result("6. The same cart priced " + n + " times gives one distinct trace", n, distinct.size() - 1L,
                "served by " + replicas.size() + " replica(s)");
    }

    private JsonNode get(String path) throws Exception {
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        return JSON.readTree(res.body());
    }
}
