package com.aptos.promo.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.sql.Timestamp;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Level 3: "what would last week's orders have cost under this draft?" (D62). */
class SimulationTest extends IntegrationTest {

    // Under ruleSet(prefix, 1000): 10% off 2 shirts (400) + 100 off the cap = 500 off 5000.
    static final long PRICED_AT_10_PERCENT = 4500;
    // Under ruleSet(prefix, 2500): 25% off 2 shirts (1000) + 100 off the cap = 1100 off 5000.
    static final long PRICED_AT_25_PERCENT = 3900;

    private String cartFor(String customer) {
        return CART.replace("\"cust-1\"", "\"" + customer + "\"");
    }

    private String confirmedOrder(String customer) {
        String quoteId = json(post("/quotes", cartFor(customer))).get("quoteId").asText();
        String redemptionId = json(redeem(customer + "-key", quoteId)).get("redemptionId").asText();
        post("/redemptions/" + redemptionId + "/confirm", "");
        return redemptionId;
    }

    private ResponseEntity<String> redeem(String key, String quoteId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", key);
        return http.postForEntity("/redemptions", new HttpEntity<>("{\"quoteId\": \"" + quoteId + "\"}", headers), String.class);
    }

    private String dbNow() {
        return jdbc.queryForObject("SELECT now()", Timestamp.class).toInstant().toString();
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }

    @Test
    void aDraftRepricesTheWindowsConfirmedOrdersAndChangesNothing() {
        publishAndWait(ruleSet("SIMBASE", 1000));
        String from = dbNow();
        String run = UUID.randomUUID().toString();
        for (int i = 0; i < 3; i++) {
            confirmedOrder("sim-" + run + "-" + i);
        }
        // Redeemed but never paid: not an order, so not simulated.
        redeem("sim-" + run + "-unpaid-key", json(post("/quotes", cartFor("sim-" + run + "-unpaid"))).get("quoteId").asText());
        long draft = createDraft(ruleSet("SIMDRAFT", 2500));   // never published

        long quotesBefore = count("quote");
        long redemptionsBefore = count("redemption");
        long activeBefore = jdbc.queryForObject("SELECT version_id FROM active_rule_set WHERE id = 1", Long.class);
        String request = "{\"version\": " + draft + ", \"from\": \"" + from + "\"}";

        ResponseEntity<String> response = post("/simulations", request);
        JsonNode s = json(response);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(s.get("orders").asInt()).isEqualTo(3);
        assertThat(s.get("ordersTruncated").asBoolean()).isFalse();
        assertThat(s.get("actualTotalMinor").asLong()).isEqualTo(3 * PRICED_AT_10_PERCENT);
        assertThat(s.get("simulatedTotalMinor").asLong()).isEqualTo(3 * PRICED_AT_25_PERCENT);
        assertThat(s.get("differenceMinor").asLong()).isEqualTo(3 * (PRICED_AT_25_PERCENT - PRICED_AT_10_PERCENT));
        assertThat(s.get("cheaper").asInt()).isEqualTo(3);
        assertThat(s.get("dearer").asInt()).isZero();
        assertThat(s.get("largestChanges")).hasSize(3)
                .allSatisfy(c -> assertThat(c.get("differenceMinor").asLong()).isEqualTo(PRICED_AT_25_PERCENT - PRICED_AT_10_PERCENT));

        // Read-only: nothing stored, nothing claimed, nothing activated, the draft is still a draft.
        assertThat(count("quote")).isEqualTo(quotesBefore);
        assertThat(count("redemption")).isEqualTo(redemptionsBefore);
        assertThat(jdbc.queryForObject("SELECT version_id FROM active_rule_set WHERE id = 1", Long.class)).isEqualTo(activeBefore);
        assertThat(jdbc.queryForObject("SELECT status FROM rule_set_version WHERE version_id = ?", String.class, draft))
                .isEqualTo("DRAFT");
        // Deterministic: the same window and draft give the same answer. Pin "to", which defaulted to now().
        String sameWindow = "{\"version\": " + draft + ", \"from\": \"" + from + "\", \"to\": \"" + s.get("to").asText() + "\"}";
        assertThat(json(post("/simulations", sameWindow))).isEqualTo(s);
    }

    @Test
    void simulatingTheVersionTheOrdersWerePricedWithChangesNoPrice() {
        long version = publishAndWait(ruleSet("SIMSAME", 1000));
        String from = dbNow();
        confirmedOrder("same-" + UUID.randomUUID());

        JsonNode s = json(post("/simulations", "{\"version\": " + version + ", \"from\": \"" + from + "\"}"));

        assertThat(s.get("orders").asInt()).isEqualTo(1);
        assertThat(s.get("differenceMinor").asLong()).isZero();
        assertThat(s.get("unchanged").asInt()).isEqualTo(1);
    }

    @Test
    void badRequestsAreRejected() {
        assertThat(post("/simulations", "{\"version\": 999999}").getStatusCode().value()).isEqualTo(404);
        assertThat(post("/simulations", "{}").getStatusCode().value()).isEqualTo(422);
        ResponseEntity<String> emptyWindow = post("/simulations",
                "{\"version\": 0, \"from\": \"2026-12-08T10:00:00Z\", \"to\": \"2026-12-08T10:00:00Z\"}");
        assertThat(emptyWindow.getStatusCode().value()).isEqualTo(422);
        assertThat(json(emptyWindow).get("message").asText()).isEqualTo("from must be before to");
    }
}
