package com.aptos.promo.pricing.model;

/** ITEM rules use cart units; ORDER rules discount the order total and use no units. */
public enum Level {
    ITEM, ORDER
}
