package com.aptos.promo.integration;

import com.aptos.promo.persistence.RedemptionRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

/**
 * A failure after the claim is made but before the redemption is stored (the moment a kill -9
 * would hurt most) must leave nothing behind, and a retry with the same key must start clean.
 */
class RedemptionCrashTest extends IntegrationTest {

    @MockitoSpyBean
    RedemptionRepository redemptions;

    @Test
    void aCrashMidTransactionLeavesNoRedemptionAndNoClaimAndTheRetrySucceeds() {
        publishAndWait(RedemptionTest.RULES);
        String customer = "crash-" + UUID.randomUUID();
        String quoteId = json(post("/quotes", """
                {"customerId": "%s", "branchId": "b", "currency": "INR", "lines": [
                  {"sku": "shirt", "category": "shirts", "unitPriceMinor": 2000, "quantity": 2}]}""".formatted(customer)))
                .get("quoteId").asText();
        String key = customer + "-key";

        // Fail once, after the claim upsert ran, at the last write of the transaction.
        doThrow(new IllegalStateException("simulated crash")).doCallRealMethod().when(redemptions).complete(any());

        assertThat(redeem(key, quoteId).getStatusCode().value()).isEqualTo(500);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM redemption WHERE idempotency_key = ?", Long.class, key)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM customer_offer_limit WHERE customer_id = ?", Long.class, customer))
                .as("the claim was rolled back with everything else").isZero();

        ResponseEntity<String> retry = redeem(key, quoteId);
        assertThat(retry.getStatusCode().value()).isEqualTo(201);
        JsonNode body = json(retry);
        assertThat(body.get("totalMinor").asLong()).as("the retry wins the offer: no ghost claim blocks it")
                .isEqualTo(RedemptionTest.WITH_OFFER);
        assertThat(jdbc.queryForObject("SELECT holder_redemption_id::text FROM customer_offer_limit WHERE customer_id = ?",
                String.class, customer)).isEqualTo(body.get("redemptionId").asText());
    }

    private ResponseEntity<String> redeem(String key, String quoteId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", key);
        return http.postForEntity("/redemptions", new HttpEntity<>("{\"quoteId\": \"" + quoteId + "\"}", headers), String.class);
    }
}
