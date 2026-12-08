package com.aptos.promo.pricing.core;

import com.aptos.promo.pricing.compile.CompiledRuleSet;
import com.aptos.promo.pricing.model.Cart;
import com.aptos.promo.pricing.model.CartLine;
import com.aptos.promo.pricing.model.Condition;
import com.aptos.promo.pricing.model.CustomerContext;
import com.aptos.promo.pricing.model.OrderThreshold;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.UnitPool;
import com.aptos.promo.pricing.money.LargestRemainderAllocator;
import com.aptos.promo.pricing.solve.ItemSearch;
import com.aptos.promo.pricing.solve.OrderDiscount;
import com.aptos.promo.pricing.solve.OrderStage;
import com.aptos.promo.pricing.solve.SearchResult;
import com.aptos.promo.pricing.trace.CanonicalJson;
import com.aptos.promo.pricing.trace.RejectionReason;
import com.aptos.promo.pricing.trace.ResultHasher;
import com.aptos.promo.pricing.trace.TraceBuilder;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;

/**
 * The pure pricing function: same inputs, same bytes out. No database, clock or randomness;
 * {@code quoteTime} is an argument. Pipeline: select rules → item search → assign units →
 * order stage → spread → trace → guard → canonical JSON and hash.
 */
public final class PricingEngine {

    /** Bumped whenever a code change could change a price; stored on each quote for replay. */
    public static final String ENGINE_VERSION = "1.0.0";

    private final long nodeBudget;

    public PricingEngine(long nodeBudget) {
        this.nodeBudget = nodeBudget;
    }

    /**
     * @param excludedRuleIds rules to leave out because their limit claim was lost (CUSTOMER_LIMIT_REACHED)
     * @throws IllegalArgumentException     if the cart lists a SKU twice (the API rejects that first)
     * @throws InvariantViolationException if the computed price does not add up (a bug; never returned)
     */
    public PricingOutcome price(CompiledRuleSet rules, Cart cart, CustomerContext context,
                                Instant quoteTime, SortedSet<String> excludedRuleIds) {
        UnitPool pool = UnitPool.of(cart);
        TraceBuilder trace = new TraceBuilder(rules.versionId(), ENGINE_VERSION);
        long gross = pool.grossMinor();

        // 1. Select: only rules indexed under this cart's SKUs and categories, then drop ineligible ones.
        List<Rule> eligibleItem = eligible(rules.itemRulesFor(pool), context, quoteTime, excludedRuleIds, trace);
        List<Rule> eligibleOrder = new ArrayList<>();
        for (Rule r : eligible(rules.orderRules(), context, quoteTime, excludedRuleIds, trace)) {
            if (gross < ((OrderThreshold) r.benefit()).minGrossMinor()) {
                trace.rejected(r, RejectionReason.THRESHOLD_NOT_MET);
            } else {
                eligibleOrder.add(r);
            }
        }

        // 2. Item search, then give the chosen applications named units and line discounts.
        SearchResult search = ItemSearch.solve(pool, eligibleItem, nodeBudget);
        for (Rule r : eligibleItem) {
            if (search.cannotBeApplied().contains(r.id())) {
                trace.rejected(r, RejectionReason.INSUFFICIENT_UNITS);
            }
        }
        UnitAssigner.Assignment assignment = UnitAssigner.assign(pool, search.solution().applications());
        assignment.applications().forEach(a -> trace.applied(a.rule(), a.units(), a.saving()));

        // 3. Lines in cart order with their item discounts; then the order stage on the item-level net.
        List<CartLine> cartLines = cart.lines();
        SortedMap<String, Integer> entryBySku = new TreeMap<>();
        for (int i = 0; i < pool.size(); i++) {
            entryBySku.put(pool.get(i).sku(), i);
        }
        long[] lineGross = new long[cartLines.size()];
        long[] lineItemDiscount = new long[cartLines.size()];
        long[] lineNetAfterItems = new long[cartLines.size()];
        for (int i = 0; i < cartLines.size(); i++) {
            CartLine l = cartLines.get(i);
            lineGross[i] = Math.multiplyExact(l.unitPriceMinor(), l.quantity());
            lineItemDiscount[i] = assignment.itemDiscountByEntry()[entryBySku.get(l.sku())];
            lineNetAfterItems[i] = lineGross[i] - lineItemDiscount[i];
        }
        long itemNet = gross - search.solution().savingMinor();
        OrderDiscount order = OrderStage.apply(eligibleOrder, gross, itemNet);
        for (Rule r : eligibleOrder) {
            Long share = order.byRule().get(r.id());
            if (share != null) {
                trace.applied(r, List.of(), share);
            }
        }
        trace.rejectUnapplied(eligibleItem);
        trace.rejectUnapplied(eligibleOrder);

        // 4. Spread the order discount over lines by their net (largest remainder, ties to the later line).
        long[] orderShare = LargestRemainderAllocator.allocate(order.totalMinor(), lineNetAfterItems);
        List<LineResult> lines = new ArrayList<>();
        for (int i = 0; i < cartLines.size(); i++) {
            CartLine l = cartLines.get(i);
            List<String> unitIds = new ArrayList<>();
            for (int u = 1; u <= l.quantity(); u++) {
                unitIds.add(l.sku() + "#" + u);
            }
            lines.add(new LineResult(l.sku(), l.quantity(), lineGross[i], lineItemDiscount[i], orderShare[i],
                    lineNetAfterItems[i] - orderShare[i], unitIds));
        }

        long discount = search.solution().savingMinor() + order.totalMinor();
        PricingResult result = new PricingResult(rules.versionId(), ENGINE_VERSION, gross, discount,
                gross - discount, lines, trace.build(search.solution().truncated()));

        // 5. Never let a price out that does not add up; then fix its bytes and hash.
        InvariantGuard.check(cart, result);
        String json = CanonicalJson.write(result);
        return new PricingOutcome(result, json, ResultHasher.sha256(json), search.nodes(), search.components(),
                search.nodeBudgetHit(), search.candidateCapHit());
    }

    /** Conditions first, then limits; rejected rules go to the trace, the rest are returned. */
    private static List<Rule> eligible(List<Rule> candidates, CustomerContext context, Instant quoteTime,
                                       SortedSet<String> excludedRuleIds, TraceBuilder trace) {
        List<Rule> eligible = new ArrayList<>();
        for (Rule r : candidates) {
            Condition failed = r.conditions().stream().filter(c -> !c.holds(context, quoteTime)).findFirst().orElse(null);
            if (failed != null) {
                trace.rejected(r, RejectionReason.conditionNotMet(failed.type()));
            } else if (excludedRuleIds.contains(r.id())
                    || (r.limitKey() != null && context.usedLimitKeys().contains(r.limitKey()))) {
                trace.rejected(r, RejectionReason.CUSTOMER_LIMIT_REACHED);
            } else {
                eligible.add(r);
            }
        }
        return eligible;
    }
}
