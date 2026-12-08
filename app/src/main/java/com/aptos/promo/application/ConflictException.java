package com.aptos.promo.application;

/** The request conflicts with current state, e.g. publishing an already published version (409). */
public class ConflictException extends RuntimeException {

    private final String code;

    public ConflictException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
