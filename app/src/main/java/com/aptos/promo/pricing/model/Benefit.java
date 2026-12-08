package com.aptos.promo.pricing.model;

/**
 * What a rule gives. Plain data: candidate generation is one exhaustive switch over
 * these types in {@code CandidateGenerator}, so adding a type is a compile error until handled.
 */
public sealed interface Benefit
        permits PercentOff, FixedOff, BuyXGetY, BundlePrice, OrderThreshold {

    /** The type name used in rule JSON and in validation errors. */
    String type();
}
