package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.BundlePrice;
import com.aptos.promo.pricing.model.BundleSlot;
import com.aptos.promo.pricing.model.BuyXGetY;
import com.aptos.promo.pricing.model.FixedOff;
import com.aptos.promo.pricing.model.OrderThreshold;
import com.aptos.promo.pricing.model.PercentOff;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.UnitPool;
import com.aptos.promo.pricing.money.Rounding;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.ToLongFunction;

/**
 * Turns one item-level rule into every way it can be applied once to the pool.
 *
 * <p>Per-unit rules (percent, fixed) give one application per matching SKU, using one unit.
 * Multi-unit offers (bundle, buy X get Y) give one application per distinct mix of SKUs that
 * fills the offer (D1), so the solver can pick the mix that leaves the right units for other rules.
 * Applications are listed in descending consumption order ("fill from the first SKU").
 */
public final class CandidateGenerator {

    /**
     * Safety cap on multi-unit mixes per rule. Only a pathological cart (e.g. 30 SKUs in one
     * bundle category) reaches it; the result is then flagged truncated rather than hanging.
     */
    public static final int MAX_CANDIDATES_PER_RULE = 2_000;

    private CandidateGenerator() {
    }

    public static Candidates generate(Rule rule, UnitPool pool) {
        return switch (rule.benefit()) {
            case PercentOff p -> perUnit(rule, pool, price -> Rounding.percentOf(price, p.basisPoints()));
            case FixedOff f -> perUnit(rule, pool, price -> Math.min(f.amountMinor(), price));
            case BuyXGetY b -> multiUnit(rule, pool,
                    List.of(new BundleSlot(b.buyScope(), b.buyCount()), new BundleSlot(b.getScope(), b.getCount())),
                    used -> cheapestGetEligible(pool, b, used));
            case BundlePrice b -> multiUnit(rule, pool, b.slots(),
                    used -> priceOf(pool, used) - b.bundlePriceMinor());
            case OrderThreshold o -> throw new IllegalArgumentException("order-level rule " + rule.id() + " uses no units");
        };
    }

    private static Candidates perUnit(Rule rule, UnitPool pool, ToLongFunction<Long> savingForPrice) {
        List<Application> apps = new ArrayList<>();
        boolean fillable = false;
        for (int i = 0; i < pool.size(); i++) {
            if (!pool.matches(rule.scope(), i)) {
                continue;
            }
            fillable = true;
            long saving = savingForPrice.applyAsLong(pool.get(i).unitPriceMinor());
            if (saving > 0) {
                int[] used = new int[pool.size()];
                used[i] = 1;
                apps.add(new Application(rule, toList(used), saving));
            }
        }
        return new Candidates(apps, fillable, false);
    }

    private static Candidates multiUnit(Rule rule, UnitPool pool, List<BundleSlot> slots,
                                        ToLongFunction<int[]> savingForMix) {
        OfferEnumerator.Result mixes = OfferEnumerator.enumerate(pool, slots, MAX_CANDIDATES_PER_RULE);
        List<Application> apps = new ArrayList<>();
        for (int[] used : mixes.mixes()) {
            long saving = savingForMix.applyAsLong(used);
            if (saving > 0) {   // a bundle dearer than its parts is not an offer
                apps.add(new Application(rule, toList(used), saving));
            }
        }
        return new Candidates(apps, !mixes.mixes().isEmpty(), mixes.capped());
    }

    /** The {@code getCount} cheapest units in the mix that the get scope accepts are free (D11). */
    private static long cheapestGetEligible(UnitPool pool, BuyXGetY offer, int[] used) {
        List<Long> eligiblePrices = new ArrayList<>();
        for (int i = 0; i < used.length; i++) {
            if (pool.matches(offer.getScope(), i)) {
                for (int k = 0; k < used[i]; k++) {
                    eligiblePrices.add(pool.get(i).unitPriceMinor());
                }
            }
        }
        eligiblePrices.sort(null);
        return eligiblePrices.stream().limit(offer.getCount()).mapToLong(Long::longValue).sum();
    }

    private static long priceOf(UnitPool pool, int[] used) {
        long total = 0;
        for (int i = 0; i < used.length; i++) {
            total = Math.addExact(total, Math.multiplyExact(pool.get(i).unitPriceMinor(), used[i]));
        }
        return total;
    }

    private static List<Integer> toList(int[] used) {
        return Arrays.stream(used).boxed().toList();
    }
}
