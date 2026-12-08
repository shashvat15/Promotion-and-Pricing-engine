package com.aptos.promo.application;

/** The requested quote or rule-set version does not exist (404). */
public class NotFoundException extends RuntimeException {
    public NotFoundException(String message) {
        super(message);
    }
}
