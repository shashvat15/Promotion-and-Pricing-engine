package com.aptos.promo.application;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What the confirmed orders in [from, to) would have cost under {@code version}.
 * {@code differenceMinor} is simulated minus actual: negative means customers would have paid less.
 *
 * @param ordersTruncated true if the window held more than {@link SimulationService#MAX_ORDERS} orders
 * @param largestChanges  the orders whose price moves most, largest absolute difference first
 */
public record Simulation(long version, Instant from, Instant to, int orders, boolean ordersTruncated,
                         long actualTotalMinor, long simulatedTotalMinor, long differenceMinor,
                         int cheaper, int dearer, int unchanged, List<OrderChange> largestChanges) {

    public record OrderChange(UUID redemptionId, long actualTotalMinor, long simulatedTotalMinor, long differenceMinor) {
    }
}
