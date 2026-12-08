package com.aptos.promo.pricing.money;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Splits an amount across weights so the shares sum to exactly the amount.
 *
 * <p>Each entry first gets floor(amount × weight / total). The few units left over
 * go to the entries with the largest remainders; equal remainders go to the later
 * entry. All arithmetic is in {@code long}, so no fraction of a paisa is lost or made up.
 */
public final class LargestRemainderAllocator {

    private LargestRemainderAllocator() {
    }

    public static long[] allocate(long amount, long[] weights) {
        if (amount < 0) {
            throw new IllegalArgumentException("amount must not be negative: " + amount);
        }
        long total = 0;
        for (long w : weights) {
            if (w < 0) {
                throw new IllegalArgumentException("weights must not be negative: " + w);
            }
            total = Math.addExact(total, w);
        }
        long[] shares = new long[weights.length];
        if (amount == 0) {
            return shares;
        }
        if (total == 0) {
            throw new IllegalArgumentException("cannot spread " + amount + " over zero total weight");
        }

        long[] remainders = new long[weights.length];
        long allocated = 0;
        for (int i = 0; i < weights.length; i++) {
            // multiplyExact: an overflow must fail loudly, never produce a wrong share
            long scaled = Math.multiplyExact(amount, weights[i]);
            shares[i] = scaled / total;
            remainders[i] = scaled % total;
            allocated += shares[i];
        }

        long leftover = amount - allocated;  // always between 0 and weights.length - 1
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < weights.length; i++) {
            order.add(i);
        }
        // Largest remainder first; on a tie the later index wins (index descending).
        order.sort(Comparator.<Integer>comparingLong(i -> remainders[i]).reversed()
                .thenComparing(Comparator.reverseOrder()));
        for (int k = 0; k < leftover; k++) {
            shares[order.get(k)]++;
        }
        return shares;
    }
}
