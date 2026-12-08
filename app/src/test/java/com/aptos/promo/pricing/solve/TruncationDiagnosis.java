package com.aptos.promo.pricing.solve;

import com.aptos.promo.persistence.StoredContext;
import com.aptos.promo.pricing.compile.CompiledRuleSet;
import com.aptos.promo.pricing.compile.RuleCompiler;
import com.aptos.promo.pricing.core.PricingEngine;
import com.aptos.promo.pricing.core.PricingOutcome;
import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.Cart;
import com.aptos.promo.pricing.model.CustomerContext;
import com.aptos.promo.pricing.model.FixedOff;
import com.aptos.promo.pricing.model.PercentOff;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.UnitPool;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Offline diagnosis of node-budget truncation on the quotes a load run stored (not part of the normal
 * suite). Re-prices every truncated quote with the current code at the normal budget and compares
 * with a 5,000,000-node reference, cached in target/ so each solver change re-measures quickly.
 * {@code ./mvnw test -Dtest=TruncationDiagnosis -Ddiagnose=true}
 */
@EnabledIfSystemProperty(named = "diagnose", matches = "true")
class TruncationDiagnosis {

    static final long BIG_BUDGET = 5_000_000;
    static final Path CACHE = Path.of("target", "diag-5m.tsv");
    static final ObjectMapper JSON = new ObjectMapper();

    record Stored(String id, Cart cart, CustomerContext ctx, Instant at) {
    }

    record Reference(long total, boolean truncated) {
    }

    record Heavy(int units, int groupsWithChoice, long rootChoices, int multiCandidates) {
    }

    record Outcome(String id, long total50k, boolean truncated50k, long nodes50k, Reference ref, List<Heavy> heavy) {
    }

    @Test
    void diagnose() throws Exception {
        CompiledRuleSet rules;
        List<Stored> carts = new ArrayList<>();
        try (Connection c = DriverManager.getConnection("jdbc:postgresql://localhost:5432/promo", "promo", "promo");
             Statement s = c.createStatement()) {
            ResultSet v = s.executeQuery("SELECT version_id, content::text FROM rule_set_version ORDER BY version_id DESC LIMIT 1");
            v.next();
            rules = RuleCompiler.compile(v.getLong(1), v.getString(2));
            // The quotes the load run stored as truncated: a fixed set, whatever the solver does now.
            ResultSet q = s.executeQuery("SELECT quote_id::text, cart::text, customer_context::text, quoted_at FROM quote "
                    + "WHERE version_id = " + rules.versionId() + " AND (trace->>'searchTruncated')::boolean ORDER BY quote_id");
            while (q.next()) {
                carts.add(new Stored(q.getString(1), JSON.readValue(q.getString(2), Cart.class),
                        JSON.readValue(q.getString(3), StoredContext.class).toContext(), q.getTimestamp(4).toInstant()));
            }
        }
        Map<String, Reference> cache = readCache();
        System.out.printf("%n== %d quotes truncated in the load run (version %d); 5M reference %s ==%n",
                carts.size(), rules.versionId(), cache.isEmpty() ? "computed now" : "from cache");

        long budget = Long.getLong("budget", BranchAndBoundSolver.DEFAULT_NODE_BUDGET);
        PricingEngine normal = new PricingEngine(budget);
        long started = System.nanoTime();
        PricingEngine big = new PricingEngine(BIG_BUDGET);
        ExecutorService pool = Executors.newFixedThreadPool(14);
        List<Future<Outcome>> futures = new ArrayList<>();
        for (Stored st : carts) {
            futures.add(pool.submit(() -> {
                PricingOutcome a = normal.price(rules, st.cart(), st.ctx(), st.at(), new TreeSet<>());
                Reference ref = cache.get(st.id());
                if (ref == null) {
                    PricingOutcome b = big.price(rules, st.cart(), st.ctx(), st.at(), new TreeSet<>());
                    ref = new Reference(b.result().totalMinor(), b.nodeBudgetHit());
                }
                return new Outcome(st.id(), a.result().totalMinor(), a.nodeBudgetHit(), a.searchNodes(), ref,
                        a.nodeBudgetHit() ? heavyComponents(rules, st) : List.of());
            }));
        }
        List<Outcome> outcomes = new ArrayList<>();
        for (Future<Outcome> f : futures) {
            outcomes.add(f.get());
        }
        pool.shutdown();
        System.out.printf("budget %,d nodes: re-priced %d carts in %.1f s wall on 14 threads (%.1f ms per cart per thread)%n", budget,
                outcomes.size(), (System.nanoTime() - started) / 1e9, (System.nanoTime() - started) / 1e6 * 14 / outcomes.size());
        System.out.printf("mean total of these carts: %.0f minor units%n", carts.stream().mapToLong(st -> outcomes.get(carts.indexOf(st)).total50k()).average().orElse(0));
        if (cache.isEmpty()) {
            writeCache(outcomes);
        }
        report(outcomes);
    }

    /** Components that cannot finish inside the normal budget, sized after dominated group members are dropped. */
    private static List<Heavy> heavyComponents(CompiledRuleSet rules, Stored st) {
        UnitPool pool = UnitPool.of(st.cart());
        SortedMap<String, List<Application>> byRule = new TreeMap<>();
        for (Rule r : rules.itemRulesFor(pool)) {
            boolean eligible = r.conditions().stream().allMatch(c -> c.holds(st.ctx(), st.at()))
                    && (r.limitKey() == null || !st.ctx().usedLimitKeys().contains(r.limitKey()));
            List<Application> apps = eligible ? CandidateGenerator.generate(r, pool).applications() : List.of();
            if (!apps.isEmpty()) {
                byRule.put(r.id(), apps);
            }
        }
        List<Heavy> heavy = new ArrayList<>();
        for (Component comp : ComponentSplitter.split(pool, byRule)) {
            if (!BranchAndBoundSolver.solve(pool, comp, BranchAndBoundSolver.DEFAULT_NODE_BUDGET).solution().truncated()) {
                continue;
            }
            Set<String> dominated = DominatedRules.in(comp);
            SortedMap<String, Integer> groupSizes = new TreeMap<>();
            comp.rules().stream().filter(r -> r.exclusivityGroup() != null && !dominated.contains(r.id()))
                    .forEach(r -> groupSizes.merge(r.exclusivityGroup(), 1, Integer::sum));
            long roots = 1;
            int withChoice = 0;
            for (int size : groupSizes.values()) {
                if (size >= 2) {
                    withChoice++;
                    roots = Math.multiplyExact(roots, size + 1L);
                }
            }
            int multi = (int) comp.candidates().stream()
                    .filter(a -> !(a.rule().benefit() instanceof PercentOff || a.rule().benefit() instanceof FixedOff)).count();
            int units = comp.entries().stream().mapToInt(e -> pool.get(e).count()).sum();
            heavy.add(new Heavy(units, withChoice, roots, multi));
        }
        return heavy;
    }

    private static void report(List<Outcome> outcomes) {
        int n = outcomes.size();
        long stillTruncated = 0;
        long optimal = 0;
        long worstGap = 0;
        long gapSum = 0;
        List<Long> gaps = new ArrayList<>();
        for (Outcome o : outcomes) {
            long gap = o.total50k() - o.ref().total();
            if (o.truncated50k()) {
                stillTruncated++;
            }
            if (gap <= 0) {
                optimal++;   // equal to (or, where the 5M reference itself was truncated, better than) the reference
            } else {
                gaps.add(gap);
                gapSum += gap;
                worstGap = Math.max(worstGap, gap);
            }
        }
        Collections.sort(gaps);
        long refUnfinished = outcomes.stream().filter(o -> o.ref().truncated()).count();
        System.out.printf("Truncated at 50,000 nodes now: %d/%d (%.1f%% of these carts)%n", stillTruncated, n, 100.0 * stillTruncated / n);
        System.out.printf("Answer equal to the 5M reference: %d/%d (%.1f%%); reference itself unfinished for %d%n",
                optimal, n, 100.0 * optimal / n, refUnfinished);
        System.out.printf("Suboptimal: %d; gap in minor units: worst %d, mean over suboptimal %.1f, median %d%n",
                gaps.size(), worstGap, gaps.isEmpty() ? 0.0 : (double) gapSum / gaps.size(), gaps.isEmpty() ? 0 : gaps.get(gaps.size() / 2));
        List<Heavy> heavy = outcomes.stream().flatMap(o -> o.heavy().stream()).toList();
        if (!heavy.isEmpty()) {
            System.out.printf("Heavy components: %d; medians after dominance: units %d, groups with 2+ rules %d, root choices %d, multi-unit candidates %d; max root choices %d%n",
                    heavy.size(), median(heavy.stream().map(h -> (long) h.units()).toList()),
                    median(heavy.stream().map(h -> (long) h.groupsWithChoice()).toList()),
                    median(heavy.stream().map(Heavy::rootChoices).toList()),
                    median(heavy.stream().map(h -> (long) h.multiCandidates()).toList()),
                    heavy.stream().mapToLong(Heavy::rootChoices).max().orElse(0));
        }
    }

    private static Map<String, Reference> readCache() throws Exception {
        Map<String, Reference> cache = new TreeMap<>();
        if (Files.exists(CACHE)) {
            for (String line : Files.readAllLines(CACHE)) {
                String[] f = line.split("\t");
                cache.put(f[0], new Reference(Long.parseLong(f[1]), Boolean.parseBoolean(f[2])));
            }
        }
        return cache;
    }

    private static void writeCache(List<Outcome> outcomes) throws Exception {
        List<String> lines = new ArrayList<>();
        outcomes.forEach(o -> lines.add(o.id() + "\t" + o.ref().total() + "\t" + o.ref().truncated()));
        Files.write(CACHE, lines);
    }

    private static long median(List<Long> values) {
        List<Long> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        return sorted.isEmpty() ? 0 : sorted.get(sorted.size() / 2);
    }
}
