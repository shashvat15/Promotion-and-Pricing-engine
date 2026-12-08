package com.aptos.promo.api;

import java.util.List;

/** A request that is well-formed JSON but not a valid cart (422). */
class InvalidRequestException extends RuntimeException {

    private final List<String> errors;

    InvalidRequestException(List<String> errors) {
        super(String.join("; ", errors));
        this.errors = List.copyOf(errors);
    }

    List<String> errors() {
        return errors;
    }
}
