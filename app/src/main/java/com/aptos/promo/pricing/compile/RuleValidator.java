package com.aptos.promo.pricing.compile;

import com.aptos.promo.pricing.model.BundlePrice;
import com.aptos.promo.pricing.model.BundleSlot;
import com.aptos.promo.pricing.model.BuyXGetY;
import com.aptos.promo.pricing.model.Condition;
import com.aptos.promo.pricing.model.FixedOff;
import com.aptos.promo.pricing.model.Level;
import com.aptos.promo.pricing.model.NthVisitInMonth;
import com.aptos.promo.pricing.model.OrderThreshold;
import com.aptos.promo.pricing.model.PercentOff;
import com.aptos.promo.pricing.model.Rule;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Checks values and cross-field rules on structurally valid rules. Returns every error found. */
final class RuleValidator {

    /**
     * Upper bound on the units in one BUY_X_GET_Y or BUNDLE_PRICE application (D1). Candidate
     * generation enumerates every SKU combination that fills an offer, so this keeps that small.
     */
    static final int MAX_UNITS_PER_OFFER = 6;

    /** Matches the CHECK on customer_offer_limit.window_days (D64). */
    static final int MAX_LIMIT_WINDOW_DAYS = 365;

    private RuleValidator() {
    }

    static List<String> validate(List<Rule> rules) {
        List<String> errors = new ArrayList<>();
        Set<String> seenIds = new TreeSet<>();
        Map<String, Set<Level>> levelsByGroup = new TreeMap<>();

        for (int i = 0; i < rules.size(); i++) {
            Rule r = rules.get(i);
            String p = "rules[" + i + "] (" + r.id() + "): ";

            if (r.id().isBlank()) {
                errors.add(p + "id must not be blank");
            }
            if (!seenIds.add(r.id())) {
                errors.add(p + "duplicate rule id");
            }
            if (r.priority() < 0) {
                errors.add(p + "priority must not be negative");
            }
            if ((r.limit() == null) != (r.limitKey() == null || r.limitKey().isBlank())) {
                errors.add(p + "limit and limitKey must be given together");
            }
            if (r.limit() != null && (r.limit().days() < 1 || r.limit().days() > MAX_LIMIT_WINDOW_DAYS)) {
                errors.add(p + "limit.days must be between 1 and " + MAX_LIMIT_WINDOW_DAYS);
            }
            for (Condition c : r.conditions()) {
                if (c instanceof NthVisitInMonth nth && nth.n() < 1) {
                    errors.add(p + "NTH_VISIT_IN_MONTH n must be positive");
                }
            }
            checkBenefit(r, p, errors);

            if (r.exclusivityGroup() != null) {
                levelsByGroup.computeIfAbsent(r.exclusivityGroup(), g -> EnumSet.noneOf(Level.class)).add(r.level());
            }
        }

        // Item and order rules are chosen in different stages, so one group cannot span both.
        levelsByGroup.forEach((group, levels) -> {
            if (levels.size() > 1) {
                errors.add("exclusivityGroup " + group + ": mixes ITEM and ORDER rules");
            }
        });
        return errors;
    }

    private static void checkBenefit(Rule r, String p, List<String> errors) {
        Level expected = r.benefit() instanceof OrderThreshold ? Level.ORDER : Level.ITEM;
        if (r.level() != expected) {
            errors.add(p + r.benefit().type() + " requires level " + expected);
        }
        boolean usesRuleScope = r.benefit() instanceof PercentOff || r.benefit() instanceof FixedOff;
        if (usesRuleScope && r.scope().isEmpty()) {
            errors.add(p + "scope must list at least one sku or category");
        }
        if (!usesRuleScope && !r.scope().isEmpty()) {
            errors.add(p + "scope is not used by " + r.benefit().type());
        }

        switch (r.benefit()) {
            case PercentOff b -> {
                if (b.basisPoints() < 1 || b.basisPoints() > 10_000) {
                    errors.add(p + "basisPoints must be between 1 and 10000");
                }
            }
            case FixedOff b -> {
                if (b.amountMinor() < 1) {
                    errors.add(p + "amountMinor must be positive");
                }
            }
            case BuyXGetY b -> {
                if (b.buyCount() < 1 || b.getCount() < 1) {
                    errors.add(p + "buy.count and get.count must be positive");
                } else if (b.buyCount() + b.getCount() > MAX_UNITS_PER_OFFER) {
                    errors.add(p + "buy.count + get.count must be at most " + MAX_UNITS_PER_OFFER);
                }
                if (b.buyScope().isEmpty() || b.getScope().isEmpty()) {
                    errors.add(p + "buy.scope and get.scope must each list at least one sku or category");
                }
            }
            case BundlePrice b -> checkBundle(b, p, errors);
            case OrderThreshold b -> {
                if (b.minGrossMinor() < 0 || b.amountMinor() < 0) {
                    errors.add(p + "minGrossMinor and amountMinor must not be negative");
                }
                if (b.basisPoints() < 0 || b.basisPoints() > 10_000) {
                    errors.add(p + "basisPoints must be between 0 and 10000");
                }
                if ((b.amountMinor() > 0) == (b.basisPoints() > 0)) {
                    errors.add(p + "exactly one of amountMinor and basisPoints must be positive");
                }
            }
        }
    }

    private static void checkBundle(BundlePrice b, String p, List<String> errors) {
        int units = 0;
        for (BundleSlot slot : b.slots()) {
            if (slot.count() < 1 || slot.scope().isEmpty()) {
                errors.add(p + "every bundle item needs a positive count and a non-empty scope");
                return;
            }
            units += slot.count();
        }
        if (units < 2 || units > MAX_UNITS_PER_OFFER) {
            errors.add(p + "a bundle must contain between 2 and " + MAX_UNITS_PER_OFFER + " units");
        }
        if (b.bundlePriceMinor() < 0) {
            errors.add(p + "bundlePriceMinor must not be negative");
        }
    }
}
