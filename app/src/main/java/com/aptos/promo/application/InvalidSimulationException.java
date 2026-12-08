package com.aptos.promo.application;

/** A simulation request that cannot be answered as asked, e.g. an empty time window (422). */
public class InvalidSimulationException extends RuntimeException {
    public InvalidSimulationException(String message) {
        super(message);
    }
}
