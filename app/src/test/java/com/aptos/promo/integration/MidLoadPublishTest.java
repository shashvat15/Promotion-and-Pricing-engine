package com.aptos.promo.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Publishes a new version while 8 threads quote continuously. Every quote must be priced
 * entirely by the version it records: rule ids in its trace all carry that version's prefix.
 */
class MidLoadPublishTest extends IntegrationTest {

    @Test
    void noQuoteMixesRulesFromTwoVersionsAndOldQuotesStillReplay() throws Exception {
        long vA = publishAndWait(ruleSet("MIDA", 1000));
        Map<Long, String> prefixByVersion = new TreeMap<>();
        prefixByVersion.put(vA, "MIDA-");

        ConcurrentLinkedQueue<JsonNode> quotes = new ConcurrentLinkedQueue<>();
        AtomicBoolean stop = new AtomicBoolean();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        for (int t = 0; t < 8; t++) {
            pool.submit(() -> {
                while (!stop.get()) {
                    quotes.add(json(post("/quotes", CART)));
                }
            });
        }

        sleep(1000);
        long vB = createDraft(ruleSet("MIDB", 2500));
        prefixByVersion.put(vB, "MIDB-");
        post("/rule-sets/" + vB + "/publish", "");
        sleep(4000);   // the switch happens 2 s after publish; keep quoting across it
        stop.set(true);
        pool.shutdown();
        assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();

        assertThat(quotes).as("enough load to make a race likely").hasSizeGreaterThan(200);
        List<Long> versionsSeen = new ArrayList<>();
        for (JsonNode q : quotes) {
            long version = q.get("version").asLong();
            String prefix = prefixByVersion.get(version);
            assertThat(prefix).as("quote priced by an unexpected version %d", version).isNotNull();
            assertThat(q.get("trace").get("version").asLong()).isEqualTo(version);
            List<String> ruleIds = new ArrayList<>();
            q.get("trace").get("applied").forEach(a -> ruleIds.add(a.get("rule").asText()));
            q.get("trace").get("rejected").forEach(r -> ruleIds.add(r.get("rule").asText()));
            assertThat(ruleIds).as("rules in a version-%d quote", version).isNotEmpty().allMatch(id -> id.startsWith(prefix));
            if (!versionsSeen.contains(version)) {
                versionsSeen.add(version);
            }
        }
        assertThat(versionsSeen).as("the load must span the switch").containsExactly(vA, vB);

        // Every quote of the old version still replays to the same hash after the switch.
        List<JsonNode> oldQuotes = quotes.stream().filter(q -> q.get("version").asLong() == vA).limit(50).toList();
        for (JsonNode q : oldQuotes) {
            JsonNode replay = json(http.getForEntity("/quotes/" + q.get("quoteId").asText() + "/replay", String.class));
            assertThat(replay.get("match").asBoolean()).isTrue();
        }
    }
}
