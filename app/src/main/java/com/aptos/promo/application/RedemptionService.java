package com.aptos.promo.application;

import com.aptos.promo.limits.LimitClaimRepository;
import com.aptos.promo.limits.VisitCounter;
import com.aptos.promo.persistence.QuoteRepository;
import com.aptos.promo.persistence.RedemptionRepository;
import com.aptos.promo.persistence.RedemptionRepository.Completion;
import com.aptos.promo.persistence.RedemptionRepository.ExistingRedemption;
import com.aptos.promo.persistence.RedemptionRepository.LockedRedemption;
import com.aptos.promo.persistence.StoredQuote;
import com.aptos.promo.pricing.compile.CompiledRuleSet;
import com.aptos.promo.pricing.core.PricingOutcome;
import com.aptos.promo.pricing.core.PricingResult;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.trace.AppliedRule;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * POST /redemptions and POST /redemptions/{id}/confirm: the only place customer state changes.
 *
 * <p>Redeem is one transaction that starts by inserting the Idempotency-Key. A crash anywhere rolls
 * everything back (redemption, claims, re-priced quote), so a retry with the same key starts clean.
 * All times are the database's: Postgres now() is the transaction start, one instant for the whole redemption.
 */
@Service
public class RedemptionService {

    static final Duration QUOTE_VALIDITY = Duration.ofMinutes(15);
    /** Must match the claim upsert's "now() + interval '10 minutes'". */
    static final Duration RESERVATION = Duration.ofMinutes(10);

    private final QuoteRepository quotes;
    private final RedemptionRepository redemptions;
    private final LimitClaimRepository claims;
    private final VisitCounter visits;
    private final QuotePricer pricer;
    private final ObjectMapper json;
    private final TransactionTemplate savepoint;

    public RedemptionService(QuoteRepository quotes, RedemptionRepository redemptions, LimitClaimRepository claims,
                             VisitCounter visits, QuotePricer pricer, ObjectMapper json,
                             PlatformTransactionManager transactions) {
        this.quotes = quotes;
        this.redemptions = redemptions;
        this.claims = claims;
        this.visits = visits;
        this.pricer = pricer;
        this.json = json;
        this.savepoint = new TransactionTemplate(transactions);
        this.savepoint.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    @Transactional
    public RedemptionResponse redeem(String idempotencyKey, UUID quoteId) {
        StoredQuote quote = quotes.find(quoteId)
                .orElseThrow(() -> new NotFoundException("quote " + quoteId + " not found"));
        UUID redemptionId = UUID.randomUUID();
        if (!redemptions.insertInProgress(redemptionId, idempotencyKey, quoteId)) {
            return storedResponse(idempotencyKey, quoteId);
        }

        // A valid quote is redeemed on its own basis; an expired one is re-priced now, under the version in force.
        QuotePricer.Basis now = pricer.fresh(quote.cart());
        boolean expired = quote.quotedAt().isBefore(now.at().minus(QUOTE_VALIDITY));
        QuotePricer.Basis basis = expired ? now : pricer.of(quote);

        SortedSet<String> lost = new TreeSet<>();
        PricingOutcome priced = pricer.price(basis, lost);
        // Re-pricing a valid quote on its own basis must reproduce it exactly. If it does not (an engine
        // change, a tampered row), refuse rather than charge a price the customer was never shown.
        if (!expired && !priced.resultSha256().equals(quote.resultSha256())) {
            throw new ConflictException("QUOTE_NOT_REPRODUCIBLE",
                    "quote " + quoteId + " no longer reproduces; request a new quote");
        }
        SortedMap<String, List<String>> claimed;
        while (true) {
            SortedMap<String, List<String>> wanted = limitedRulesByKey(basis.rules(), priced.result());
            List<String> lostNow = claimAllOrNone(quote.cart().customerId(), wanted, redemptionId);
            if (lostNow.isEmpty()) {
                claimed = wanted;
                break;
            }
            // Losing a claim is not an error: re-price without those rules (traced CUSTOMER_LIMIT_REACHED).
            lost.addAll(lostNow);
            priced = pricer.price(basis, lost);
        }

        // Any price that differs from the stored quote becomes a quote of its own, so it can be replayed (D4).
        UUID pricedQuoteId = expired || !lost.isEmpty() ? pricer.store(basis, lost, priced) : quoteId;
        PricingResult r = priced.result();
        RedemptionResponse response = new RedemptionResponse(redemptionId, "PENDING_PAYMENT", r.totalMinor(),
                r.trace(), now.at().plus(RESERVATION));
        redemptions.complete(new Completion(redemptionId, pricedQuoteId, response.reservedUntil(), r.totalMinor(),
                write(r.lines()), write(r.trace()), write(new ArrayList<>(claimed.keySet())), write(response)));
        return response;
    }

    /**
     * Claims every limit key in one savepoint. If any is lost, the whole round rolls back to the
     * savepoint, so no claim is kept for a rule the re-priced cart may no longer use. Each retry
     * excludes more rules, so this ends after at most one round per limited rule.
     *
     * @return ids of the rules whose claim was lost; empty means every claim is now held
     */
    private List<String> claimAllOrNone(String customerId, SortedMap<String, List<String>> rulesByKey,
                                        UUID redemptionId) {
        return savepoint.execute(status -> {
            List<String> lostRules = new ArrayList<>();
            rulesByKey.forEach((limitKey, ruleIds) -> {
                if (!claims.claim(customerId, limitKey, redemptionId)) {
                    lostRules.addAll(ruleIds);
                }
            });
            if (!lostRules.isEmpty()) {
                status.setRollbackOnly();
            }
            return lostRules;
        });
    }

    /** Applied rules that carry a limit, grouped by limit key: rules sharing a key are claimed once. */
    private static SortedMap<String, List<String>> limitedRulesByKey(CompiledRuleSet rules, PricingResult result) {
        SortedMap<String, List<String>> byKey = new TreeMap<>();
        for (AppliedRule applied : result.trace().applied()) {
            Rule rule = rules.rule(applied.rule()).orElseThrow();
            if (rule.limitKey() != null) {
                byKey.computeIfAbsent(rule.limitKey(), k -> new ArrayList<>()).add(rule.id());
            }
        }
        return byKey;
    }

    private RedemptionResponse storedResponse(String idempotencyKey, UUID quoteId) {
        ExistingRedemption existing = redemptions.findByKey(idempotencyKey);
        if (!existing.requestedQuoteId().equals(quoteId)) {
            throw new ConflictException("IDEMPOTENCY_KEY_REUSED",
                    "Idempotency-Key was already used to redeem quote " + existing.requestedQuoteId());
        }
        try {
            return json.readValue(existing.responseJson(), RedemptionResponse.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("stored redemption response no longer reads", e);
        }
    }

    /**
     * One transaction: claims CONFIRMED, visit counted, redemption CONFIRMED. If any claim is no
     * longer held unexpired by this redemption, nothing changes and the client gets 409.
     */
    @Transactional
    public Confirmation confirm(UUID redemptionId) {
        LockedRedemption r = redemptions.lockForConfirm(redemptionId)
                .orElseThrow(() -> new NotFoundException("redemption " + redemptionId + " not found"));
        if ("CONFIRMED".equals(r.status())) {
            return new Confirmation("CONFIRMED");   // a retried confirm changes nothing twice
        }
        if ("EXPIRED".equals(r.status()) || !r.live()
                || claims.confirm(r.customerId(), r.claimedLimitKeysJson(), redemptionId) != r.claimedCount()) {
            throw new ConflictException("RESERVATION_EXPIRED",
                    "reservation expired; create a new redemption to get a fresh price");
        }
        visits.recordConfirmedOrder(r.customerId());
        redemptions.markConfirmed(redemptionId);
        return new Confirmation("CONFIRMED");
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialise " + value.getClass().getSimpleName(), e);
        }
    }
}
