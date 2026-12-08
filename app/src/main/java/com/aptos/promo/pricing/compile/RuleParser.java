package com.aptos.promo.pricing.compile;

import com.aptos.promo.pricing.model.Benefit;
import com.aptos.promo.pricing.model.BundlePrice;
import com.aptos.promo.pricing.model.BundleSlot;
import com.aptos.promo.pricing.model.BuyXGetY;
import com.aptos.promo.pricing.model.Condition;
import com.aptos.promo.pricing.model.FixedOff;
import com.aptos.promo.pricing.model.Level;
import com.aptos.promo.pricing.model.Limit;
import com.aptos.promo.pricing.model.NthVisitInMonth;
import com.aptos.promo.pricing.model.OrderThreshold;
import com.aptos.promo.pricing.model.PercentOff;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.Scope;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Turns rule-set JSON ({@code {"rules": [...]}}) into {@link Rule} records, checking
 * structure only: required fields, JSON types, known type names, no unknown fields.
 * Values (ranges, cross-field rules) are checked afterwards by {@link RuleValidator}.
 */
final class RuleParser {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final JsonFields f = new JsonFields();

    private RuleParser() {
    }

    static List<Rule> parse(String json) {
        return new RuleParser().parseRuleSet(json);
    }

    private List<Rule> parseRuleSet(String json) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new InvalidRuleSetException(List.of("$: invalid JSON: " + e.getOriginalMessage()));
        }
        if (root == null || !root.isObject() || !root.path("rules").isArray()) {
            throw new InvalidRuleSetException(List.of("$: expected an object with a \"rules\" array"));
        }
        f.allowOnly(root, "$", Set.of("rules"));

        List<Rule> rules = new ArrayList<>();
        JsonNode array = root.get("rules");
        for (int i = 0; i < array.size(); i++) {
            Rule rule = rule(array.get(i), "rules[" + i + "]");
            if (rule != null) {
                rules.add(rule);
            }
        }
        if (f.errorCount() > 0) {
            throw new InvalidRuleSetException(f.errors());
        }
        return rules;
    }

    private Rule rule(JsonNode node, String path) {
        if (!f.isObject(node, path)) {
            return null;
        }
        int errorsBefore = f.errorCount();
        f.allowOnly(node, path, Set.of("id", "limitKey", "priority", "exclusivityGroup", "level",
                "scope", "conditions", "benefit", "limit"));

        String id = f.text(node, "id", path, true);
        String limitKey = f.text(node, "limitKey", path, false);
        int priority = f.intValue(node, "priority", path, true);
        String group = f.text(node, "exclusivityGroup", path, false);
        Level level = level(node, path);
        Scope scope = node.hasNonNull("scope") ? scope(node.get("scope"), path + ".scope")
                : new Scope(List.of(), List.of());
        List<Condition> conditions = conditions(node, path);
        Benefit benefit = f.required(node, "benefit", path) ? benefit(node.get("benefit"), path + ".benefit") : null;
        Limit limit = node.hasNonNull("limit") ? limit(node.get("limit"), path + ".limit") : null;

        // A rule with any error is dropped; the whole set is rejected at the end anyway.
        if (f.errorCount() > errorsBefore) {
            return null;
        }
        return new Rule(id, limitKey, priority, group, level, scope, conditions, benefit, limit);
    }

    private Level level(JsonNode node, String path) {
        String value = f.text(node, "level", path, true);
        if (value == null) {
            return null;
        }
        try {
            return Level.valueOf(value);
        } catch (IllegalArgumentException e) {
            f.error(path + ".level: must be ITEM or ORDER");
            return null;
        }
    }

    private List<Condition> conditions(JsonNode node, String path) {
        List<Condition> conditions = new ArrayList<>();
        if (!node.hasNonNull("conditions")) {
            return conditions;
        }
        JsonNode array = node.get("conditions");
        if (!array.isArray()) {
            f.error(path + ".conditions: must be an array");
            return conditions;
        }
        for (int i = 0; i < array.size(); i++) {
            String p = path + ".conditions[" + i + "]";
            JsonNode c = array.get(i);
            if (!f.isObject(c, p)) {
                continue;
            }
            String type = f.text(c, "type", p, true);
            if ("NTH_VISIT_IN_MONTH".equals(type)) {
                f.allowOnly(c, p, Set.of("type", "n"));
                conditions.add(new NthVisitInMonth(f.intValue(c, "n", p, true)));
            } else if (type != null) {
                f.error(p + ".type: unknown condition type '" + type + "'");
            }
        }
        return conditions;
    }

    private Benefit benefit(JsonNode node, String path) {
        if (!f.isObject(node, path)) {
            return null;
        }
        String type = f.text(node, "type", path, true);
        if (type == null) {
            return null;
        }
        switch (type) {
            case "PERCENT_OFF" -> {
                f.allowOnly(node, path, Set.of("type", "basisPoints"));
                return new PercentOff(f.intValue(node, "basisPoints", path, true));
            }
            case "FIXED_OFF" -> {
                f.allowOnly(node, path, Set.of("type", "amountMinor"));
                return new FixedOff(f.longValue(node, "amountMinor", path, true));
            }
            case "BUY_X_GET_Y" -> {
                f.allowOnly(node, path, Set.of("type", "buy", "get"));
                BundleSlot buy = f.required(node, "buy", path) ? slot(node.get("buy"), path + ".buy") : null;
                BundleSlot get = f.required(node, "get", path) ? slot(node.get("get"), path + ".get") : null;
                return buy == null || get == null ? null
                        : new BuyXGetY(buy.scope(), buy.count(), get.scope(), get.count());
            }
            case "BUNDLE_PRICE" -> {
                f.allowOnly(node, path, Set.of("type", "items", "bundlePriceMinor"));
                long price = f.longValue(node, "bundlePriceMinor", path, true);
                List<BundleSlot> slots = bundleItems(node, path);
                return slots == null ? null : new BundlePrice(slots, price);
            }
            case "ORDER_THRESHOLD" -> {
                f.allowOnly(node, path, Set.of("type", "minGrossMinor", "amountMinor", "basisPoints"));
                return new OrderThreshold(f.longValue(node, "minGrossMinor", path, true),
                        f.longValue(node, "amountMinor", path, false),
                        f.intValue(node, "basisPoints", path, false));
            }
            default -> {
                f.error(path + ".type: unknown benefit type '" + type + "'");
                return null;
            }
        }
    }

    private List<BundleSlot> bundleItems(JsonNode node, String path) {
        if (!f.required(node, "items", path)) {
            return null;
        }
        JsonNode array = node.get("items");
        if (!array.isArray()) {
            f.error(path + ".items: must be an array");
            return null;
        }
        List<BundleSlot> slots = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            BundleSlot slot = slot(array.get(i), path + ".items[" + i + "]");
            if (slot != null) {
                slots.add(slot);
            }
        }
        return slots;
    }

    private BundleSlot slot(JsonNode node, String path) {
        if (!f.isObject(node, path)) {
            return null;
        }
        f.allowOnly(node, path, Set.of("scope", "count"));
        int count = f.intValue(node, "count", path, true);
        Scope scope = f.required(node, "scope", path) ? scope(node.get("scope"), path + ".scope") : null;
        return scope == null ? null : new BundleSlot(scope, count);
    }

    private Limit limit(JsonNode node, String path) {
        if (!f.isObject(node, path)) {
            return null;
        }
        f.allowOnly(node, path, Set.of("type", "days"));
        String type = f.text(node, "type", path, true);
        if (type != null && !type.equals("ONCE_PER_CUSTOMER_PER_DAYS")) {
            f.error(path + ".type: unknown limit type '" + type + "'");
        }
        return new Limit(f.intValue(node, "days", path, true));
    }

    private Scope scope(JsonNode node, String path) {
        if (!f.isObject(node, path)) {
            return null;
        }
        f.allowOnly(node, path, Set.of("skus", "categories"));
        return new Scope(f.strings(node, "skus", path), f.strings(node, "categories", path));
    }
}
