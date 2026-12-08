package com.aptos.promo.registry;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

/** Part of readiness: a replica takes no traffic until the versions in force at start-up are compiled. */
@Component   // health key "ruleRegistry" comes from the class name minus "HealthIndicator"
public class RuleRegistryHealthIndicator implements HealthIndicator {

    private final RuleRegistry registry;

    public RuleRegistryHealthIndicator(RuleRegistry registry) {
        this.registry = registry;
    }

    @Override
    public Health health() {
        return registry.isReady()
                ? Health.up().build()
                : Health.down().withDetail("reason", "rule sets not compiled yet").build();
    }
}
