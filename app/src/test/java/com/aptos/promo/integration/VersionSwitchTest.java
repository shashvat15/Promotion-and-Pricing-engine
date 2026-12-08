package com.aptos.promo.integration;

import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/** The database decides which version prices each quote (D43). */
class VersionSwitchTest extends IntegrationTest {

    @Autowired
    MeterRegistry meters;

    private double compilations() {
        return meters.counter("pricing.ruleset.compilations").count();
    }

    @Test
    void aStaleReplicaServesTheNewVersionAtOnceAndCompilesItOnceFor50ConcurrentQuotes() throws Exception {
        long v = createDraft(ruleSet("STALE", 1500));
        double before = compilations();

        // Publish behind the app's back: no NOTIFY, effective immediately. This replica has not compiled v.
        jdbc.update("UPDATE rule_set_version SET status = 'PUBLISHED' WHERE version_id = ?", v);
        jdbc.update("UPDATE active_rule_set SET previous_version_id = version_id, version_id = ?, effective_at = now() WHERE id = 1", v);

        ExecutorService pool = Executors.newFixedThreadPool(50);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<JsonNode>> quotes = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            quotes.add(pool.submit(() -> {
                start.await();
                return json(post("/quotes", CART));
            }));
        }
        start.countDown();
        for (Future<JsonNode> q : quotes) {
            assertThat(q.get().get("version").asLong()).as("no lag: the very first quotes use the new version").isEqualTo(v);
        }
        pool.shutdown();

        // Whoever got there first (a request or the 2 s poll) compiled it; nobody else did.
        assertThat(compilations() - before).isEqualTo(1.0);
    }

    @Test
    void everyQuoteIssuedAtOrAfterEffectiveAtUsesTheNewVersionAndNoneBeforeIt() throws Exception {
        long vOld = publishAndWait(ruleSet("EDGEOLD", 1000));
        AtomicBoolean stop = new AtomicBoolean();
        ExecutorService pool = Executors.newFixedThreadPool(6);
        for (int t = 0; t < 6; t++) {
            pool.submit(() -> {
                while (!stop.get()) {
                    post("/quotes", CART);
                }
            });
        }
        sleep(500);
        long vNew = createDraft(ruleSet("EDGENEW", 2500));
        Instant effectiveAt = Instant.parse(json(post("/rule-sets/" + vNew + "/publish", "")).get("effectiveAt").asText());
        sleep(3500);
        stop.set(true);
        pool.shutdown();
        assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();

        // quoted_at is the same database now() that chose the version, so this boundary is exact.
        record Row(Instant quotedAt, long version) {
        }
        List<Row> rows = jdbc.query("SELECT quoted_at, version_id FROM quote WHERE version_id IN (?, ?)",
                (rs, n) -> new Row(rs.getTimestamp(1).toInstant(), rs.getLong(2)), vOld, vNew);
        long before = 0;
        long after = 0;
        for (Row r : rows) {
            boolean issuedAfter = !r.quotedAt().isBefore(effectiveAt);
            assertThat(r.version()).as("quote at %s, effective_at %s", r.quotedAt(), effectiveAt)
                    .isEqualTo(issuedAfter ? vNew : vOld);
            if (issuedAfter) {
                after++;
            } else {
                before++;
            }
        }
        assertThat(before).as("quotes in the 2 s before the switch").isGreaterThan(20);
        assertThat(after).as("quotes after the switch").isGreaterThan(20);
    }

    @Test
    void aVersionReplacedWithinTwoSecondsIsNeverServed() {
        long base = publishAndWait(ruleSet("BASE", 1000));
        long first = createDraft(ruleSet("FIRST", 1500));
        long second = createDraft(ruleSet("SECOND", 2000));

        post("/rule-sets/" + first + "/publish", "");
        post("/rule-sets/" + second + "/publish", "");

        assertThat(json(post("/quotes", CART)).get("version").asLong()).as("still the base until effective_at").isEqualTo(base);
        assertThat(jdbc.queryForObject("SELECT previous_version_id FROM active_rule_set WHERE id = 1", Long.class))
                .as("the version in force at the second publish was base, not first").isEqualTo(base);
        waitUntilActive(second);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM quote WHERE version_id = ?", Long.class, first)).isZero();
    }
}
