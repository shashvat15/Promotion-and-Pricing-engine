package com.aptos.promo.pricing.compile;

import java.util.List;

/** A rule set that cannot be published. Carries every error found, not just the first. */
public class InvalidRuleSetException extends RuntimeException {

    private final List<String> errors;

    public InvalidRuleSetException(List<String> errors) {
        super(String.join("; ", errors));
        this.errors = List.copyOf(errors);
    }

    public List<String> errors() {
        return errors;
    }
}
