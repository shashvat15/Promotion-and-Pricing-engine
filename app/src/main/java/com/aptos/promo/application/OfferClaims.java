package com.aptos.promo.application;

import com.aptos.promo.limits.LimitClaimRepository;
import com.aptos.promo.limits.VisitSlotRepository;
import com.aptos.promo.pricing.compile.CompiledRuleSet;
import com.aptos.promo.pricing.core.PricingResult;
import com.aptos.promo.pricing.model.Condition;
import com.aptos.promo.pricing.model.NthVisitInMonth;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.trace.AppliedRule;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The state a price needs before it can be charged: once-per-N-days limit claims (D44, D64) and
 * Nth-visit slots (D65), all taken in one savepoint round.
 */
@Component
class OfferClaims {

    /** One limit key to claim: the longest window of the applied rules sharing it, and those rules. */
    record LimitClaim(int windowDays, List<String> ruleIds) {
    }

    /** What a price needs: limit keys and Nth-visit slots (in {@code month}). */
    record Wanted(SortedMap<String, LimitClaim> limits, SortedSet<Integer> visitSlots, YearMonth month) {
    }

    /** What a round lost: rules to exclude (limits) and visit slots now taken. Empty = everything held. */
    record Lost(List<String> limitedRules, SortedSet<Integer> visitSlots) {
        boolean nothing() {
            return limitedRules.isEmpty() && visitSlots.isEmpty();
        }
    }

    private final LimitClaimRepository limits;
    private final VisitSlotRepository slots;
    private final TransactionTemplate savepoint;

    OfferClaims(LimitClaimRepository limits, VisitSlotRepository slots, PlatformTransactionManager transactions) {
        this.limits = limits;
        this.slots = slots;
        this.savepoint = new TransactionTemplate(transactions);
        this.savepoint.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    /** Applied rules with a limit (grouped by key, so a shared key is claimed once) and the Nth-visit slots they need. */
    static Wanted wantedBy(CompiledRuleSet rules, PricingResult result, YearMonth month) {
        SortedMap<String, LimitClaim> byKey = new TreeMap<>();
        SortedSet<Integer> visitSlots = new TreeSet<>();
        for (AppliedRule applied : result.trace().applied()) {
            Rule rule = rules.rule(applied.rule()).orElseThrow();
            if (rule.limitKey() != null) {
                LimitClaim existing = byKey.get(rule.limitKey());
                List<String> ids = new ArrayList<>(existing == null ? List.of() : existing.ruleIds());
                ids.add(rule.id());
                int window = Math.max(existing == null ? 0 : existing.windowDays(), rule.limit().days());
                byKey.put(rule.limitKey(), new LimitClaim(window, ids));
            }
            for (Condition c : rule.conditions()) {
                if (c instanceof NthVisitInMonth nth) {
                    visitSlots.add(nth.n());
                }
            }
        }
        return new Wanted(byKey, visitSlots, month);
    }

    /**
     * Claims everything in one savepoint. If anything is lost, the whole round rolls back to the
     * savepoint, so nothing is held for a rule the re-priced cart may no longer use (D44).
     */
    Lost claimAllOrNone(String customerId, Wanted wanted, UUID redemptionId) {
        return savepoint.execute(status -> {
            List<String> lostRules = new ArrayList<>();
            wanted.limits().forEach((key, claim) -> {
                if (!limits.claim(customerId, key, claim.windowDays(), redemptionId)) {
                    lostRules.addAll(claim.ruleIds());
                }
            });
            SortedSet<Integer> lostSlots = new TreeSet<>();
            for (int n : wanted.visitSlots()) {
                if (!slots.claim(customerId, wanted.month(), n, redemptionId)) {
                    lostSlots.add(n);
                }
            }
            Lost lost = new Lost(lostRules, lostSlots);
            if (!lost.nothing()) {
                status.setRollbackOnly();
            }
            return lost;
        });
    }
}
