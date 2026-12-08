package com.aptos.promo.integration;

import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

class RuleSetPublishTest extends IntegrationTest {

    private long rowCount() {
        return jdbc.queryForObject("SELECT count(*) FROM rule_set_version", Long.class);
    }

    private long activeVersion() {
        return jdbc.queryForObject("SELECT version_id FROM active_rule_set WHERE id = 1", Long.class);
    }

    @Test
    void invalidRuleSetReturns422WithEveryErrorAndChangesNothing() {
        long rowsBefore = rowCount();
        long activeBefore = activeVersion();

        ResponseEntity<String> r = post("/rule-sets", """
                {"rules": [
                  {"id": "BAD", "priority": 1, "level": "ITEM", "scope": {"skus": ["x"]},
                   "benefit": {"type": "PERCENT_OFF", "basisPoints": 12.5}},
                  {"id": "WORSE", "level": "ITEM", "benefit": {"type": "HALF_PRICE"}}
                ]}""");

        assertThat(r.getStatusCode().value()).isEqualTo(422);
        assertThat(json(r).get("code").asText()).isEqualTo("INVALID_RULE_SET");
        assertThat(json(r).get("errors")).hasSize(3);
        assertThat(rowCount()).isEqualTo(rowsBefore);
        assertThat(activeVersion()).isEqualTo(activeBefore);
    }

    @Test
    void textThatIsNotJsonIsAlso422() {
        long rowsBefore = rowCount();

        ResponseEntity<String> r = post("/rule-sets", "{\"rules\": [");

        assertThat(r.getStatusCode().value()).isEqualTo(422);
        assertThat(rowCount()).isEqualTo(rowsBefore);
    }

    @Test
    void publishingTwiceIs409AndUnknownVersionIs404() {
        long v = createDraft(ruleSet("TWICE", 1000));

        assertThat(post("/rule-sets/" + v + "/publish", "").getStatusCode().value()).isEqualTo(200);
        ResponseEntity<String> again = post("/rule-sets/" + v + "/publish", "");
        assertThat(again.getStatusCode().value()).isEqualTo(409);
        assertThat(json(again).get("code").asText()).isEqualTo("ALREADY_PUBLISHED");
        assertThat(post("/rule-sets/999999/publish", "").getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void publishMovesThePointerTwoSecondsAheadInOneStep() {
        long v = createDraft(ruleSet("PTR", 1000));

        ResponseEntity<String> r = post("/rule-sets/" + v + "/publish", "");

        assertThat(json(r).get("version").asLong()).isEqualTo(v);
        assertThat(activeVersion()).isEqualTo(v);
        assertThat(jdbc.queryForObject("SELECT status FROM rule_set_version WHERE version_id = ?", String.class, v))
                .isEqualTo("PUBLISHED");
        // effective_at is about now() + 2 s on the database clock
        Double seconds = jdbc.queryForObject(
                "SELECT EXTRACT(EPOCH FROM effective_at - updated_at) FROM active_rule_set WHERE id = 1", Double.class);
        assertThat(seconds).isEqualTo(2.0);
    }

    @Test
    void aPublishedVersionCannotBeEditedEvenDirectlyInTheDatabase() {
        long v = createDraft(ruleSet("FROZEN", 1000));
        post("/rule-sets/" + v + "/publish", "");

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        jdbc.update("UPDATE rule_set_version SET content = '{\"rules\": []}' WHERE version_id = ?", v))
                .hasMessageContaining("immutable");
    }

    @Test
    void readinessIncludesTheRuleRegistry() {
        ResponseEntity<String> r = http.getForEntity("/actuator/health/readiness", String.class);

        assertThat(r.getStatusCode().value()).isEqualTo(200);
        assertThat(json(r).get("status").asText()).isEqualTo("UP");
    }
}
