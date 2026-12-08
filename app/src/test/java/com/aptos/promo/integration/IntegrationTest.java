package com.aptos.promo.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.time.Duration;
import java.time.Instant;

/**
 * Boots the whole app against a real Postgres 16 in Docker. One container is shared by every
 * integration test class (started once, stopped when the JVM exits).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
abstract class IntegrationTest {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry props) {
        props.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        props.add("spring.datasource.username", POSTGRES::getUsername);
        props.add("spring.datasource.password", POSTGRES::getPassword);
    }

    static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    TestRestTemplate http;

    @Autowired
    JdbcTemplate jdbc;

    /** Two rules whose ids start with {@code prefix}, so a quote's trace shows which version priced it. */
    static String ruleSet(String prefix, int shirtBasisPoints) {
        return """
                {"rules": [
                  {"id": "%1$s-SHIRT", "priority": 0, "level": "ITEM", "scope": {"categories": ["shirts"]},
                   "benefit": {"type": "PERCENT_OFF", "basisPoints": %2$d}},
                  {"id": "%1$s-CAP", "priority": 0, "level": "ITEM", "scope": {"skus": ["no-such-sku"], "categories": ["hats"]},
                   "benefit": {"type": "FIXED_OFF", "amountMinor": 100}}
                ]}""".formatted(prefix, shirtBasisPoints);
    }

    static final String CART = """
            {"customerId": "cust-1", "branchId": "branch-4", "currency": "INR", "lines": [
              {"sku": "shirt", "category": "shirts", "unitPriceMinor": 2000, "quantity": 2},
              {"sku": "cap", "category": "hats", "unitPriceMinor": 1000, "quantity": 1}]}""";

    ResponseEntity<String> post(String path, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return http.postForEntity(path, new HttpEntity<>(body, headers), String.class);
    }

    JsonNode json(ResponseEntity<String> response) {
        try {
            return JSON.readTree(response.getBody());
        } catch (Exception e) {
            throw new AssertionError("not JSON: " + response.getBody(), e);
        }
    }

    long createDraft(String ruleSetJson) {
        ResponseEntity<String> r = post("/rule-sets", ruleSetJson);
        if (r.getStatusCode().value() != 201) {
            throw new AssertionError("draft rejected: " + r.getBody());
        }
        return json(r).get("version").asLong();
    }

    /** Creates, publishes and waits until this replica prices with the new version. */
    long publishAndWait(String ruleSetJson) {
        long version = createDraft(ruleSetJson);
        ResponseEntity<String> r = post("/rule-sets/" + version + "/publish", "");
        if (!r.getStatusCode().is2xxSuccessful()) {
            throw new AssertionError("publish failed: " + r.getBody());
        }
        waitUntilActive(version);
        return version;
    }

    void waitUntilActive(long version) {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(15));
        while (Instant.now().isBefore(deadline)) {
            if (json(post("/quotes", CART)).get("version").asLong() == version) {
                return;
            }
            sleep(200);
        }
        throw new AssertionError("version " + version + " never became active");
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
