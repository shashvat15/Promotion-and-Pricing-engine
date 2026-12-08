package com.aptos.promo.pricing.model;

/** ONCE_PER_CUSTOMER_PER_DAYS: one confirmed redemption per customer per rolling {@code days}. */
public record Limit(int days) {
}
