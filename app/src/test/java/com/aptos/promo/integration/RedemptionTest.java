package com.aptos.promo.integration;

import com.aptos.promo.application.ReservationExpiryJob;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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

class RedemptionTest extends IntegrationTest {

    /** LIM-40 is once per customer per 30 days and beats UNL-10, so it is applied whenever the claim is won. */
    static final String RULES = """
            {"rules": [
              {"id": "LIM-40", "limitKey": "shirt-40", "priority": 0, "level": "ITEM", "scope": {"categories": ["shirts"]},
               "benefit": {"type": "PERCENT_OFF", "basisPoints": 4000}, "limit": {"type": "ONCE_PER_CUSTOMER_PER_DAYS", "days": 30}},
              {"id": "UNL-10", "priority": 0, "level": "ITEM", "scope": {"categories": ["shirts"]},
               "benefit": {"type": "PERCENT_OFF", "basisPoints": 1000}}
            ]}""";
    static final long WITH_OFFER = 2400;      // 2 x 2000 less 40%
    static final long WITHOUT_OFFER = 3600;   // 2 x 2000 less 10%

    private static Long rulesVersion;

    @Autowired
    ReservationExpiryJob expiryJob;

    @BeforeEach
    void rulesInForce() {
        // Other test classes publish their own versions; make sure ours is the one in force.
        if (rulesVersion == null || quote("probe").get("version").asLong() != rulesVersion) {
            rulesVersion = publishAndWait(RULES);
        }
    }

    JsonNode quote(String customerId) {
        return json(post("/quotes", """
                {"customerId": "%s", "branchId": "branch-4", "currency": "INR", "lines": [
                  {"sku": "shirt", "category": "shirts", "unitPriceMinor": 2000, "quantity": 2}]}""".formatted(customerId)));
    }

    ResponseEntity<String> redeem(String key, String quoteId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", key);
        return http.postForEntity("/redemptions", new HttpEntity<>("{\"quoteId\": \"" + quoteId + "\"}", headers), String.class);
    }

    ResponseEntity<String> confirm(String redemptionId) {
        return post("/redemptions/" + redemptionId + "/confirm", "");
    }

    static boolean applied(JsonNode response, String ruleId) {
        for (JsonNode a : response.get("trace").get("applied")) {
            if (a.get("rule").asText().equals(ruleId)) {
                return true;
            }
        }
        return false;
    }

    <T> List<T> concurrently(int n, java.util.function.IntFunction<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int index = i;
            futures.add(pool.submit(() -> {
                start.await();
                return task.apply(index);
            }));
        }
        start.countDown();
        List<T> results = new ArrayList<>();
        for (Future<T> f : futures) {
            results.add(f.get());
        }
        pool.shutdown();
        return results;
    }

    @Test
    void twoHundredConcurrentRedemptionsOfAOncePer30DaysOfferByOneCustomerExactlyOneWins() throws Exception {
        String customer = "c200-" + UUID.randomUUID();
        JsonNode q = quote(customer);
        assertThat(applied(q, "LIM-40")).as("the quote shows the offer; quoting claims nothing").isTrue();
        String quoteId = q.get("quoteId").asText();

        List<ResponseEntity<String>> responses = concurrently(200, i -> redeem(customer + "-key-" + i, quoteId));

        List<JsonNode> winners = new ArrayList<>();
        for (ResponseEntity<String> r : responses) {
            assertThat(r.getStatusCode().value()).isEqualTo(201);
            JsonNode body = json(r);
            assertThat(body.get("status").asText()).isEqualTo("PENDING_PAYMENT");
            if (applied(body, "LIM-40")) {
                winners.add(body);
                assertThat(body.get("totalMinor").asLong()).isEqualTo(WITH_OFFER);
            } else {
                assertThat(body.get("totalMinor").asLong()).isEqualTo(WITHOUT_OFFER);
                assertThat(body.get("trace").get("rejected").toString())
                        .contains("{\"rule\":\"LIM-40\",\"reason\":\"CUSTOMER_LIMIT_REACHED\"}");
            }
        }
        assertThat(winners).hasSize(1);
        String winnerId = winners.get(0).get("redemptionId").asText();

        // Confirm all 200 at once: only the winner holds a claim, so still exactly one confirmed use.
        List<ResponseEntity<String>> confirmations = concurrently(200, i -> confirm(json(responses.get(i)).get("redemptionId").asText()));
        assertThat(confirmations).allSatisfy(c -> assertThat(c.getStatusCode().value()).isEqualTo(200));

        var claim = jdbc.queryForMap("SELECT state, holder_redemption_id::text AS holder FROM customer_offer_limit WHERE customer_id = ?", customer);
        assertThat(claim.get("state")).isEqualTo("CONFIRMED");
        assertThat(claim.get("holder")).isEqualTo(winnerId);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM redemption
                 WHERE requested_quote_id = ?::uuid AND status = 'CONFIRMED'
                   AND trace -> 'applied' @> '[{"rule": "LIM-40"}]'""", Long.class, quoteId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT confirmed_orders FROM customer_visit WHERE customer_id = ?", Integer.class, customer))
                .isEqualTo(200);
    }

    @Test
    void aLosersRepricedOrderIsStoredAsItsOwnQuoteAndReplays() {
        String customer = "loser-" + UUID.randomUUID();
        String quoteId = quote(customer).get("quoteId").asText();
        redeem(customer + "-a", quoteId);                                   // wins the claim
        JsonNode loser = json(redeem(customer + "-b", quoteId));            // same quote, claim lost

        String pricedQuote = jdbc.queryForObject("SELECT quote_id::text FROM redemption WHERE redemption_id = ?::uuid",
                String.class, loser.get("redemptionId").asText());
        assertThat(pricedQuote).isNotEqualTo(quoteId);
        JsonNode replay = json(http.getForEntity("/quotes/" + pricedQuote + "/replay", String.class));
        assertThat(replay.get("match").asBoolean()).isTrue();
        assertThat(replay.get("replayed").get("totalMinor").asLong()).isEqualTo(WITHOUT_OFFER);
        assertThat(replay.get("replayed").get("trace").get("rejected").toString()).contains("CUSTOMER_LIMIT_REACHED");
    }

    @Test
    void aRepeatedIdempotencyKeyReturnsTheIdenticalResponseEvenWhenConcurrent() throws Exception {
        String customer = "dup-" + UUID.randomUUID();
        String quoteId = quote(customer).get("quoteId").asText();
        String key = customer + "-key";

        List<ResponseEntity<String>> responses = concurrently(20, i -> redeem(key, quoteId));
        ResponseEntity<String> later = redeem(key, quoteId);

        assertThat(responses).allSatisfy(r -> {
            assertThat(r.getStatusCode().value()).isEqualTo(201);
            assertThat(json(r)).isEqualTo(json(later));
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM redemption WHERE idempotency_key = ?", Long.class, key)).isEqualTo(1);
        assertThat(applied(json(later), "LIM-40")).as("one redemption, and it holds the claim").isTrue();
    }

    @Test
    void reusingAKeyForADifferentQuoteIs409() {
        String customer = "reuse-" + UUID.randomUUID();
        redeem(customer + "-key", quote(customer).get("quoteId").asText());

        ResponseEntity<String> r = redeem(customer + "-key", quote(customer).get("quoteId").asText());

        assertThat(r.getStatusCode().value()).isEqualTo(409);
        assertThat(json(r).get("code").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void anExpiredReservationCanBeReclaimedAndALateConfirmIs409() {
        String customer = "exp-" + UUID.randomUUID();
        JsonNode first = json(redeem(customer + "-a", quote(customer).get("quoteId").asText()));
        assertThat(applied(first, "LIM-40")).isTrue();
        String firstId = first.get("redemptionId").asText();

        // Ten minutes pass with no payment (moved on the database clock, which is the only clock used).
        jdbc.update("UPDATE customer_offer_limit SET reserved_until = now() - interval '1 second' WHERE customer_id = ?", customer);
        jdbc.update("UPDATE redemption SET reserved_until = now() - interval '1 second' WHERE redemption_id = ?::uuid", firstId);

        JsonNode second = json(redeem(customer + "-b", quote(customer).get("quoteId").asText()));
        assertThat(applied(second, "LIM-40")).as("expired reservation is simply reclaimed: no sweeper needed").isTrue();

        ResponseEntity<String> late = confirm(firstId);
        assertThat(late.getStatusCode().value()).isEqualTo(409);
        assertThat(json(late).get("code").asText()).isEqualTo("RESERVATION_EXPIRED");
        assertThat(confirm(second.get("redemptionId").asText()).getStatusCode().value()).isEqualTo(200);

        expiryJob.markExpired();
        assertThat(jdbc.queryForObject("SELECT status FROM redemption WHERE redemption_id = ?::uuid", String.class, firstId))
                .isEqualTo("EXPIRED");
    }

    @Test
    void afterAConfirmedUseTheOfferIsGoneFor30DaysInQuotesAndRedemptions() {
        String customer = "used-" + UUID.randomUUID();
        JsonNode first = json(redeem(customer + "-a", quote(customer).get("quoteId").asText()));
        confirm(first.get("redemptionId").asText());

        JsonNode laterQuote = quote(customer);
        assertThat(applied(laterQuote, "LIM-40")).isFalse();
        assertThat(laterQuote.get("trace").get("rejected").toString())
                .contains("{\"rule\":\"LIM-40\",\"reason\":\"CUSTOMER_LIMIT_REACHED\"}");
        assertThat(json(redeem(customer + "-b", laterQuote.get("quoteId").asText())).get("totalMinor").asLong())
                .isEqualTo(WITHOUT_OFFER);
    }

    @Test
    void confirmingTwiceCountsTheVisitOnce() {
        String customer = "twice-" + UUID.randomUUID();
        String id = json(redeem(customer + "-a", quote(customer).get("quoteId").asText())).get("redemptionId").asText();

        assertThat(json(confirm(id)).get("status").asText()).isEqualTo("CONFIRMED");
        assertThat(json(confirm(id)).get("status").asText()).isEqualTo("CONFIRMED");
        assertThat(jdbc.queryForObject("SELECT confirmed_orders FROM customer_visit WHERE customer_id = ?", Integer.class, customer))
                .isEqualTo(1);
    }

    @Test
    void anExpiredQuoteIsRepricedUnderTheVersionInForce() {
        String customer = "old-" + UUID.randomUUID();
        String quoteId = quote(customer).get("quoteId").asText();
        jdbc.update("UPDATE quote SET quoted_at = now() - interval '16 minutes' WHERE quote_id = ?::uuid", quoteId);

        JsonNode r = json(redeem(customer + "-a", quoteId));

        assertThat(r.get("trace").get("version").asLong()).isEqualTo(rulesVersion);
        assertThat(jdbc.queryForObject("SELECT quote_id::text FROM redemption WHERE redemption_id = ?::uuid",
                String.class, r.get("redemptionId").asText())).isNotEqualTo(quoteId);
    }

    @Test
    void aQuoteThatNoLongerReproducesIsRefusedNotChargedAtADifferentPrice() {
        String customer = "repro-" + UUID.randomUUID();
        String quoteId = quote(customer).get("quoteId").asText();
        // Stands in for an engine change or a tampered row: the stored hash no longer matches a re-price.
        jdbc.update("UPDATE quote SET result_sha256 = repeat('0', 64) WHERE quote_id = ?::uuid", quoteId);

        ResponseEntity<String> r = redeem(customer + "-a", quoteId);

        assertThat(r.getStatusCode().value()).isEqualTo(409);
        assertThat(json(r).get("code").asText()).isEqualTo("QUOTE_NOT_REPRODUCIBLE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM redemption WHERE requested_quote_id = ?::uuid", Long.class, quoteId))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM customer_offer_limit WHERE customer_id = ?", Long.class, customer))
                .as("refused before any claim").isZero();
    }

    @Test
    void badRequestsChangeNothing() {
        String unknownQuote = UUID.randomUUID().toString();
        assertThat(redeem("k-unknown-" + unknownQuote, unknownQuote).getStatusCode().value()).isEqualTo(404);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM redemption WHERE idempotency_key = ?", Long.class,
                "k-unknown-" + unknownQuote)).isZero();
        assertThat(post("/redemptions", "{\"quoteId\": \"" + unknownQuote + "\"}").getStatusCode().value())
                .as("missing Idempotency-Key").isEqualTo(400);
        assertThat(confirm(UUID.randomUUID().toString()).getStatusCode().value()).isEqualTo(404);
    }
}
