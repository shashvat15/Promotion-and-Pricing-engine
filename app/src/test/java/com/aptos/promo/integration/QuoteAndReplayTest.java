package com.aptos.promo.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class QuoteAndReplayTest extends IntegrationTest {

    @Test
    void replayUsesTheQuotesOwnVersionAndMatchesItsHashAfterANewerPublish() {
        long v1 = publishAndWait(ruleSet("OLD", 1000));    // 10% off shirts
        JsonNode q1 = json(post("/quotes", CART));
        assertThat(q1.get("version").asLong()).isEqualTo(v1);
        assertThat(q1.get("totalMinor").asLong()).isEqualTo(5000 - 400 - 100);   // 10% of the shirts + 100 off the cap

        long v2 = publishAndWait(ruleSet("NEW", 2500));    // 25% off shirts
        JsonNode q2 = json(post("/quotes", CART));
        assertThat(q2.get("version").asLong()).isEqualTo(v2);
        assertThat(q2.get("totalMinor").asLong()).isEqualTo(5000 - 1000 - 100);  // 25% of the shirts + 100 off the cap

        JsonNode replay = json(http.getForEntity("/quotes/" + q1.get("quoteId").asText() + "/replay", String.class));

        assertThat(replay.get("match").asBoolean()).isTrue();
        assertThat(replay.get("replayedHash").asText()).isEqualTo(replay.get("originalHash").asText());
        assertThat(replay.get("replayed").get("version").asLong()).isEqualTo(v1);
        assertThat(replay.get("replayed").get("totalMinor").asLong()).isEqualTo(4500);
        assertThat(replay.get("replayed").get("trace")).isEqualTo(replay.get("original").get("trace"));
    }

    @Test
    void theQuoteRowIsStoredWithItsVersionContextAndHash() {
        JsonNode q = json(post("/quotes", CART));
        UUID id = UUID.fromString(q.get("quoteId").asText());

        var row = jdbc.queryForMap("SELECT version_id, engine_version, node_budget, total_minor, result_sha256 FROM quote WHERE quote_id = ?", id);

        assertThat(((Number) row.get("version_id")).longValue()).isEqualTo(q.get("version").asLong());
        assertThat(((Number) row.get("total_minor")).longValue()).isEqualTo(q.get("totalMinor").asLong());
        assertThat(((Number) row.get("node_budget")).longValue()).as("the budget is part of the stored basis").isEqualTo(250_000);
        assertThat((String) row.get("result_sha256")).matches("[0-9a-f]{64}");
    }

    @Test
    void anInvalidCartIs422WithEveryProblem() {
        ResponseEntity<String> r = post("/quotes", """
                {"customerId": "c", "branchId": "b", "currency": "inr", "lines": [
                  {"sku": "shirt", "category": "shirts", "unitPriceMinor": 2000, "quantity": 0},
                  {"sku": "shirt", "category": "shirts", "unitPriceMinor": 2000, "quantity": 1}]}""");

        assertThat(r.getStatusCode().value()).isEqualTo(422);
        assertThat(json(r).get("errors").toString())
                .contains("currency", "lines[0].quantity", "lines[1].sku: shirt appears on more than one line");
    }

    @Test
    void aFractionalPriceIsRejectedNotTruncated() {
        ResponseEntity<String> r = post("/quotes", """
                {"customerId": "c", "branchId": "b", "currency": "INR", "lines": [
                  {"sku": "shirt", "category": "shirts", "unitPriceMinor": 1999.5, "quantity": 1}]}""");

        assertThat(r.getStatusCode().value()).isEqualTo(400);
    }

    @org.springframework.beans.factory.annotation.Autowired
    io.micrometer.core.instrument.MeterRegistry meters;

    @Test
    void everyPricingRunRecordsSearchMetrics() {
        // Boot tests disable the Prometheus exporter, so check the meters themselves; the scrape is checked on the stack.
        long before = meters.get("pricing.search.nodes").summary().count();

        post("/quotes", CART);

        assertThat(meters.get("pricing.search.nodes").summary().count()).isEqualTo(before + 1);
        assertThat(meters.get("pricing.search.components").summary().count()).isPositive();
        assertThat(meters.get("pricing.search.truncated").tag("reason", "node_budget").counter()).isNotNull();
        assertThat(meters.get("pricing.search.truncated").tag("reason", "candidate_cap").counter()).isNotNull();
    }

    @Test
    void replayOfAnUnknownQuoteIs404() {
        assertThat(http.getForEntity("/quotes/" + UUID.randomUUID() + "/replay", String.class).getStatusCode().value())
                .isEqualTo(404);
    }
}
