package com.aptos.promo.pricing.model;

import java.util.Comparator;
import java.util.List;

/**
 * The cart compressed to one entry per SKU, sorted by SKU. The search works on counts
 * (how many units of entry i), never on individual units, so the two shirts in
 * "shirt#1, shirt#2" are not tried as two symmetric choices.
 */
public record UnitPool(List<PoolEntry> entries) {

    public UnitPool {
        entries = List.copyOf(entries);
        for (int i = 1; i < entries.size(); i++) {
            if (entries.get(i - 1).sku().compareTo(entries.get(i).sku()) >= 0) {
                throw new IllegalArgumentException("pool entries must be sorted by SKU with no duplicates");
            }
        }
    }

    /** Rejects a cart that lists the same SKU twice (D14); the API turns that into a 422. */
    public static UnitPool of(Cart cart) {
        List<PoolEntry> entries = cart.lines().stream()
                .map(l -> new PoolEntry(l.sku(), l.category(), l.unitPriceMinor(), l.quantity()))
                .sorted(Comparator.comparing(PoolEntry::sku))
                .toList();
        return new UnitPool(entries);
    }

    public int size() {
        return entries.size();
    }

    public PoolEntry get(int index) {
        return entries.get(index);
    }

    public int[] counts() {
        return entries.stream().mapToInt(PoolEntry::count).toArray();
    }

    public long grossMinor() {
        long gross = 0;
        for (PoolEntry e : entries) {
            gross = Math.addExact(gross, Math.multiplyExact(e.unitPriceMinor(), e.count()));
        }
        return gross;
    }

    public boolean matches(Scope scope, int index) {
        PoolEntry e = entries.get(index);
        return scope.matches(e.sku(), e.category());
    }
}
