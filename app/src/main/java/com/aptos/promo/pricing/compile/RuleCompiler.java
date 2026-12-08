package com.aptos.promo.pricing.compile;

import com.aptos.promo.pricing.model.Rule;

import java.util.List;

/** Parse, validate, index. Runs once per publish, never on the request path. */
public final class RuleCompiler {

    private RuleCompiler() {
    }

    /** @throws InvalidRuleSetException with every error found; nothing is compiled. */
    public static CompiledRuleSet compile(long versionId, String ruleSetJson) {
        List<Rule> rules = RuleParser.parse(ruleSetJson);
        List<String> errors = RuleValidator.validate(rules);
        if (!errors.isEmpty()) {
            throw new InvalidRuleSetException(errors);
        }
        return new CompiledRuleSet(versionId, rules);
    }
}
