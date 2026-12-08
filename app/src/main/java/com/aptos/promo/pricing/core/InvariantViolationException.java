package com.aptos.promo.pricing.core;

/** A computed price broke a money invariant. Never returned to a customer: the API answers 500. */
public class InvariantViolationException extends RuntimeException {

    public InvariantViolationException(String message) {
        super(message);
    }
}
