package com.aptos.promo.pricing.compile;

import com.aptos.promo.pricing.model.Level;
import com.aptos.promo.pricing.model.PoolEntry;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.Scope;
import com.aptos.promo.pricing.model.UnitPool;

import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;

/**
 * One immutable rule-set version, indexed so a quote only looks at rules that touch
 * its SKUs or categories (typically tens out of hundreds). Built once per publish.
 * Every map is a TreeMap, so iteration order never depends on hashing.
 */
public final class CompiledRuleSet {

    private final long versionId;
    private final NavigableMap<String, Rule> byId = new TreeMap<>();
    private final NavigableMap<String, List<Rule>> bySku = new TreeMap<>();
    private final NavigableMap<String, List<Rule>> byCategory = new TreeMap<>();
    private final List<Rule> orderLevel;

    /** Assumes the rules are already validated; {@link RuleCompiler} is the normal way in. */
    public CompiledRuleSet(long versionId, List<Rule> rules) {
        this.versionId = versionId;
        List<Rule> orders = new ArrayList<>();
        for (Rule rule : rules) {
            byId.put(rule.id(), rule);
        }
        for (Rule rule : byId.values()) {           // id order, so every index list is sorted by id
            if (rule.level() == Level.ORDER) {
                orders.add(rule);
                continue;
            }
            for (Scope scope : rule.touchedScopes()) {
                scope.skus().forEach(sku -> addOnce(bySku, sku, rule));
                scope.categories().forEach(cat -> addOnce(byCategory, cat, rule));
            }
        }
        this.orderLevel = List.copyOf(orders);
    }

    private static void addOnce(NavigableMap<String, List<Rule>> index, String key, Rule rule) {
        List<Rule> list = index.computeIfAbsent(key, k -> new ArrayList<>());
        if (list.isEmpty() || list.get(list.size() - 1) != rule) {
            list.add(rule);
        }
    }

    /** Item-level rules touching any SKU or category in the pool, each once, sorted by rule id. */
    public List<Rule> itemRulesFor(UnitPool pool) {
        NavigableMap<String, Rule> found = new TreeMap<>();
        for (PoolEntry entry : pool.entries()) {
            bySku.getOrDefault(entry.sku(), List.of()).forEach(r -> found.put(r.id(), r));
            byCategory.getOrDefault(entry.category(), List.of()).forEach(r -> found.put(r.id(), r));
        }
        return List.copyOf(found.values());
    }

    /** Order-level rules, sorted by rule id. */
    public List<Rule> orderRules() {
        return orderLevel;
    }

    public Optional<Rule> rule(String id) {
        return Optional.ofNullable(byId.get(id));
    }

    public long versionId() {
        return versionId;
    }

    public int size() {
        return byId.size();
    }
}
