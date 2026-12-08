package com.aptos.promo.api;

import java.util.List;

/** Every error response: a stable code for clients, a message for people, and per-field errors if any. */
public record ApiError(String code, String message, List<String> errors) {
}
