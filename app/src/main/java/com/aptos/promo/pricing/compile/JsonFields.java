package com.aptos.promo.pricing.compile;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Typed reads from a JSON tree that record an error (with its path) instead of throwing,
 * so the parser can keep going and report every problem at once. On failure a reader
 * returns a neutral value; the caller discards a rule that produced any error.
 */
final class JsonFields {

    private final List<String> errors = new ArrayList<>();

    List<String> errors() {
        return errors;
    }

    int errorCount() {
        return errors.size();
    }

    void error(String message) {
        errors.add(message);
    }

    String text(JsonNode node, String field, String path, boolean isRequired) {
        if (!present(node, field, path, isRequired)) {
            return null;
        }
        JsonNode v = node.get(field);
        if (!v.isTextual()) {
            errors.add(path + "." + field + ": must be a string");
            return null;
        }
        return v.asText();
    }

    /** Integers only: a fractional amount of money or basis points is an error, never rounded. */
    long longValue(JsonNode node, String field, String path, boolean isRequired) {
        if (!present(node, field, path, isRequired)) {
            return 0;
        }
        JsonNode v = node.get(field);
        if (!v.isIntegralNumber() || !v.canConvertToLong()) {
            errors.add(path + "." + field + ": must be an integer");
            return 0;
        }
        return v.asLong();
    }

    int intValue(JsonNode node, String field, String path, boolean isRequired) {
        if (!present(node, field, path, isRequired)) {
            return 0;
        }
        JsonNode v = node.get(field);
        if (!v.isIntegralNumber() || !v.canConvertToInt()) {
            errors.add(path + "." + field + ": must be an integer");
            return 0;
        }
        return v.asInt();
    }

    List<String> strings(JsonNode node, String field, String path) {
        List<String> values = new ArrayList<>();
        if (!node.hasNonNull(field)) {
            return values;
        }
        JsonNode array = node.get(field);
        if (!array.isArray()) {
            errors.add(path + "." + field + ": must be an array of strings");
            return values;
        }
        for (JsonNode v : array) {
            if (!v.isTextual()) {
                errors.add(path + "." + field + ": must be an array of strings");
                return values;
            }
            values.add(v.asText());
        }
        return values;
    }

    boolean required(JsonNode node, String field, String path) {
        return present(node, field, path, true);
    }

    boolean isObject(JsonNode node, String path) {
        if (node == null || !node.isObject()) {
            errors.add(path + ": must be an object");
            return false;
        }
        return true;
    }

    /** Unknown fields are errors: a typo such as "basisPoint" must not silently mean "no discount". */
    void allowOnly(JsonNode node, String path, Set<String> allowed) {
        for (Iterator<String> it = node.fieldNames(); it.hasNext(); ) {
            String name = it.next();
            if (!allowed.contains(name)) {
                errors.add(path + "." + name + ": unknown field");
            }
        }
    }

    private boolean present(JsonNode node, String field, String path, boolean isRequired) {
        if (node.hasNonNull(field)) {
            return true;
        }
        if (isRequired) {
            errors.add(path + "." + field + ": required");
        }
        return false;
    }
}
