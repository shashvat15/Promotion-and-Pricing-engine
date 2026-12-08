package com.aptos.promo.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/** Nth-visit slot claims (D65) and configurable limit windows (D64), against real Postgres. */
class NthVisitAndLimitWindowTest extends IntegrationTest {

    static final String RULES = """
            {"rules": [
              {"id": "FIRST50", "priority": 0, "level": "ITEM", "scope": {"categories": ["shirts"]},
               "conditions": [{"type": "NTH_VISIT_IN_MONTH", "n": 1}], "benefit": {"type": "PERCENT_OFF", "basisPoints": 5000}},
              {"id": "UNL10", "priority": 0, "level": "ITEM", "scope": {"categories": ["shirts"]},
               "benefit": {"type": "PERCENT_OFF", "basisPoints": 1000}},
              {"id": "WEEKLY", "limitKey": "weekly-cap", "priority": 0, "level": "ITEM", "scope": {"skus": ["cap"]},
               "benefit": {"type": "FIXED_OFF", "amountMinor": 300}, "limit": {"type": "ONCE_PER_CUSTOMER_PER_DAYS", "days": 7}},
              {"id": "MONTHLY", "limitKey": "monthly-hat", "priority": 0, "level": "ITEM", "scope": {"skus": ["hat"]},
               "benefit": {"type": "FIXED_OFF", "amountMinor": 300}, "limit": {"type": "ONCE_PER_CUSTOMER_PER_DAYS", "days": 30}}
            ]}""";
    static final long FIRST_VISIT_TOTAL = 2000;   // 2 x 2000 shirts at 50% off
    static final long LATER_VISIT_TOTAL = 3600;   // 2 x 2000 shirts at 10% off

    private static Long rulesVersion;

    @BeforeEach
    void rulesInForce() {
        if (rulesVersion == null || json(post("/quotes", shirts("probe"))).get("version").asLong() != rulesVersion) {
            rulesVersion = publishAndWait(RULES);
        }
    }

    static String shirts(String customer) {
        return cart(customer, "{\"sku\": \"shirt\", \"category\": \"shirts\", \"unitPriceMinor\": 2000, \"quantity\": 2}");
    }

    static String cart(String customer, String line) {
        return "{\"customerId\": \"" + customer + "\", \"branchId\": \"b\", \"currency\": \"INR\", \"lines\": [" + line + "]}";
    }

    JsonNode quote(String cart) {
        return json(post("/quotes", cart));
    }

    ResponseEntity<String> redeem(String key, String quoteId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", key);
        return http.postForEntity("/redemptions", new HttpEntity<>("{\"quoteId\": \"" + quoteId + "\"}", headers), String.class);
    }

    ResponseEntity<String> confirm(JsonNode redemption) {
        return post("/redemptions/" + redemption.get("redemptionId").asText() + "/confirm", "");
    }

    static boolean applied(JsonNode r, String rule) {
        return r.get("trace").get("applied").toString().contains("\"rule\":\"" + rule + "\"");
    }

    int visits(String customer) {
        return jdbc.queryForObject("SELECT coalesce(sum(confirmed_orders), 0)::int FROM customer_visit WHERE customer_id = ?",
                Integer.class, customer);
    }

    @Test
    void fiftyConcurrentFirstVisitsGiveTheFirstVisitDiscountExactlyOnce() throws Exception {
        String customer = "nth50-" + UUID.randomUUID();
        JsonNode q = quote(shirts(customer));
        assertThat(applied(q, "FIRST50")).isTrue();

        ExecutorService pool = Executors.newFixedThreadPool(50);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<JsonNode>> futures = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            String key = customer + "-" + i;
            futures.add(pool.submit(() -> {
                start.await();
                return json(redeem(key, q.get("quoteId").asText()));
            }));
        }
        start.countDown();
        List<JsonNode> winners = new ArrayList<>();
        List<JsonNode> losers = new ArrayList<>();
        for (Future<JsonNode> f : futures) {
            JsonNode r = f.get();
            (applied(r, "FIRST50") ? winners : losers).add(r);
        }
        pool.shutdown();

        assertThat(winners).hasSize(1);
        assertThat(winners.get(0).get("totalMinor").asLong()).isEqualTo(FIRST_VISIT_TOTAL);
        assertThat(losers).hasSize(49).allSatisfy(r -> {
            assertThat(r.get("totalMinor").asLong()).isEqualTo(LATER_VISIT_TOTAL);
            assertThat(r.get("trace").get("rejected").toString())
                    .contains("{\"rule\":\"FIRST50\",\"reason\":\"CONDITION_NOT_MET:NTH_VISIT_IN_MONTH\"}");
        });

        // The winner pays first and is visit 1; the others follow. Every confirm succeeds.
        assertThat(confirm(winners.get(0)).getStatusCode().value()).isEqualTo(200);
        losers.forEach(r -> assertThat(confirm(r).getStatusCode().value()).isEqualTo(200));
        assertThat(visits(customer)).isEqualTo(50);
        assertThat(jdbc.queryForObject("SELECT holder_redemption_id::text FROM customer_visit_slot WHERE customer_id = ? AND n = 1 AND state = 'CONFIRMED'",
                String.class, customer)).isEqualTo(winners.get(0).get("redemptionId").asText());

        // A loser's price (slot 1 taken) is its own quote and replays exactly.
        String loserQuote = jdbc.queryForObject("SELECT quote_id::text FROM redemption WHERE redemption_id = ?::uuid",
                String.class, losers.get(0).get("redemptionId").asText());
        assertThat(json(http.getForEntity("/quotes/" + loserQuote + "/replay", String.class)).get("match").asBoolean()).isTrue();
    }

    @Test
    void anOrderConfirmedInBetweenTakesTheVisitAndTheStaleFirstVisitPriceIsRefused() {
        String customer = "between-" + UUID.randomUUID();
        JsonNode firstVisitQuote = quote(shirts(customer));
        JsonNode b = json(redeem(customer + "-b", firstVisitQuote.get("quoteId").asText()));
        assertThat(applied(b, "FIRST50")).isTrue();   // B holds slot 1

        // While B holds slot 1, a new quote does not offer the first-visit price (D13-style pre-exclusion).
        assertThat(applied(quote(shirts(customer)), "FIRST50")).isFalse();

        // Order A (a cap, no Nth-visit rule) is paid first, so A is visit 1.
        JsonNode a = json(redeem(customer + "-a", quote(cart(customer,
                "{\"sku\": \"cap\", \"category\": \"hats\", \"unitPriceMinor\": 1000, \"quantity\": 1}")).get("quoteId").asText()));
        assertThat(confirm(a).getStatusCode().value()).isEqualTo(200);

        // B can no longer be visit 1: its first-visit price is refused, never charged.
        ResponseEntity<String> late = confirm(b);
        assertThat(late.getStatusCode().value()).isEqualTo(409);
        assertThat(json(late).get("code").asText()).isEqualTo("VISIT_SLOT_TAKEN");

        // Redeeming the same quote again gives the up-to-date price, which then confirms.
        JsonNode retry = json(redeem(customer + "-b-retry", firstVisitQuote.get("quoteId").asText()));
        assertThat(applied(retry, "FIRST50")).isFalse();
        assertThat(retry.get("totalMinor").asLong()).isEqualTo(LATER_VISIT_TOTAL);
        assertThat(confirm(retry).getStatusCode().value()).isEqualTo(200);
        assertThat(visits(customer)).isEqualTo(2);
    }

    @Test
    void anExpiredVisitSlotReservationCanBeReclaimed() {
        String customer = "slotexp-" + UUID.randomUUID();
        JsonNode first = json(redeem(customer + "-1", quote(shirts(customer)).get("quoteId").asText()));
        assertThat(applied(first, "FIRST50")).isTrue();

        jdbc.update("UPDATE customer_visit_slot SET reserved_until = now() - interval '1 second' WHERE customer_id = ?", customer);
        jdbc.update("UPDATE redemption SET reserved_until = now() - interval '1 second' WHERE redemption_id = ?::uuid",
                first.get("redemptionId").asText());

        JsonNode second = json(redeem(customer + "-2", quote(shirts(customer)).get("quoteId").asText()));
        assertThat(applied(second, "FIRST50")).as("the abandoned reservation is simply reclaimed").isTrue();
        assertThat(json(confirm(first)).get("code").asText()).isEqualTo("RESERVATION_EXPIRED");
        assertThat(confirm(second).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void eachLimitUsesItsOwnWindow() {
        String customer = "window-" + UUID.randomUUID();
        String capAndHat = cart(customer, "{\"sku\": \"cap\", \"category\": \"hats\", \"unitPriceMinor\": 1000, \"quantity\": 1}, "
                + "{\"sku\": \"hat\", \"category\": \"hats\", \"unitPriceMinor\": 1000, \"quantity\": 1}");
        JsonNode first = json(redeem(customer + "-1", quote(capAndHat).get("quoteId").asText()));
        assertThat(applied(first, "WEEKLY")).isTrue();
        assertThat(applied(first, "MONTHLY")).isTrue();
        confirm(first);

        // Eight days later: past the 7-day window, still inside the 30-day one.
        jdbc.update("UPDATE customer_offer_limit SET last_redeemed_at = now() - interval '8 days' WHERE customer_id = ?", customer);

        JsonNode laterQuote = quote(capAndHat);
        assertThat(applied(laterQuote, "WEEKLY")).as("7-day offer is available again").isTrue();
        assertThat(laterQuote.get("trace").get("rejected").toString())
                .contains("{\"rule\":\"MONTHLY\",\"reason\":\"CUSTOMER_LIMIT_REACHED\"}");
        JsonNode second = json(redeem(customer + "-2", laterQuote.get("quoteId").asText()));
        assertThat(applied(second, "WEEKLY")).isTrue();
        assertThat(applied(second, "MONTHLY")).isFalse();
        assertThat(confirm(second).getStatusCode().value()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT window_days FROM customer_offer_limit WHERE customer_id = ? AND limit_key = 'weekly-cap'",
                Integer.class, customer)).isEqualTo(7);
    }
}
