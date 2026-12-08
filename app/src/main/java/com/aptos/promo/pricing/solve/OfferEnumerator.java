package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.BundleSlot;
import com.aptos.promo.pricing.model.UnitPool;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Lists every distinct mix of units (count per pool entry) that fills a sequence of slots,
 * e.g. [2 shirts, 1 cap]. Slots are filled one after another from what is left, so a unit
 * is never used twice. Different slot fillings that use the same units are one mix.
 */
final class OfferEnumerator {

    record Result(List<int[]> mixes, boolean capped) {
    }

    private final UnitPool pool;
    private final List<BundleSlot> slots;
    private final int cap;
    private final int[] used;
    // Keyed by the mix itself so duplicates collapse; descending order = "fill from the first SKU".
    private final NavigableMap<List<Integer>, int[]> found =
            new TreeMap<>(Application.CONSUMPTION_ORDER.reversed());
    private boolean capped;

    private OfferEnumerator(UnitPool pool, List<BundleSlot> slots, int cap) {
        this.pool = pool;
        this.slots = slots;
        this.cap = cap;
        this.used = new int[pool.size()];
    }

    static Result enumerate(UnitPool pool, List<BundleSlot> slots, int cap) {
        OfferEnumerator e = new OfferEnumerator(pool, slots, cap);
        e.fillSlot(0);
        return new Result(new ArrayList<>(e.found.values()), e.capped);
    }

    private void fillSlot(int slotIndex) {
        if (capped) {
            return;
        }
        if (slotIndex == slots.size()) {
            List<Integer> key = Arrays.stream(used).boxed().toList();
            if (!found.containsKey(key)) {
                if (found.size() == cap) {
                    capped = true;
                    return;
                }
                found.put(key, used.clone());
            }
            return;
        }
        BundleSlot slot = slots.get(slotIndex);
        List<Integer> eligible = new ArrayList<>();
        for (int i = 0; i < pool.size(); i++) {
            if (pool.matches(slot.scope(), i)) {
                eligible.add(i);
            }
        }
        pick(slotIndex, eligible, 0, slot.count());
    }

    /** Choose how many of the slot's units come from eligible.get(k), then move to k + 1. */
    private void pick(int slotIndex, List<Integer> eligible, int k, int stillNeeded) {
        if (capped) {
            return;
        }
        if (stillNeeded == 0) {
            fillSlot(slotIndex + 1);
            return;
        }
        if (k == eligible.size()) {
            return;   // not enough units left for this slot
        }
        int index = eligible.get(k);
        int available = pool.get(index).count() - used[index];
        for (int take = Math.min(available, stillNeeded); take >= 0; take--) {
            used[index] += take;
            pick(slotIndex, eligible, k + 1, stillNeeded - take);
            used[index] -= take;
        }
    }
}
