package com.aptos.promo.application;

import com.aptos.promo.limits.LimitClaimRepository;
import com.aptos.promo.limits.VisitCounter;
import com.aptos.promo.limits.VisitSlotRepository;
import com.aptos.promo.persistence.QuoteRepository;
import com.aptos.promo.persistence.RedemptionRepository;
import com.aptos.promo.persistence.RedemptionRepository.Completion;
import com.aptos.promo.persistence.RedemptionRepository.ExistingRedemption;
import com.aptos.promo.persistence.RedemptionRepository.LockedRedemption;
import com.aptos.promo.persistence.StoredQuote;
import com.aptos.promo.pricing.core.PricingOutcome;
import com.aptos.promo.pricing.core.PricingResult;
import com.aptos.promo.pricing.model.CustomerContext;
import com.aptos.promo.pricing.model.NthVisitInMonth;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.SortedSet;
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
    /** Must match the claim upserts' "now() + interval '10 minutes'". */
    static final Duration RESERVATION = Duration.ofMinutes(10);

    private final QuoteRepository quotes;
    private final RedemptionRepository redemptions;
    private final LimitClaimRepository limits;
    private final VisitSlotRepository slots;
    private final VisitCounter visits;
    private final OfferClaims offerClaims;
    private final QuotePricer pricer;
    private final ObjectMapper json;

    public RedemptionService(QuoteRepository quotes, RedemptionRepository redemptions, LimitClaimRepository limits,
                             VisitSlotRepository slots, VisitCounter visits, OfferClaims offerClaims,
                             QuotePricer pricer, ObjectMapper json) {
        this.quotes = quotes;
        this.redemptions = redemptions;
        this.limits = limits;
        this.slots = slots;
        this.visits = visits;
        this.offerClaims = offerClaims;
        this.pricer = pricer;
        this.json = json;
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
        boolean changed = expired;

        // Stale Nth-visit guard (D65): visits confirmed or slots held since the quote mean this order can no
        // longer be those visit numbers. Re-price only if that changes the price.
        YearMonth month = YearMonth.from(basis.at().atZone(NthVisitInMonth.BUSINESS_ZONE));
        if (!expired && month.equals(now.customer().month())) {
            QuotePricer.Basis current = basis.withCustomer(withSlotsTakenSince(basis.customer(), now.customer()));
            PricingOutcome repriced = pricer.price(current, lost);
            if (!repriced.resultSha256().equals(priced.resultSha256())) {
                basis = current;
                priced = repriced;
                changed = true;
            }
        }

        // Claim what the price needs, in savepoint rounds (D44). Every lost claim adds an excluded rule or a
        // taken slot, so the rounds end: at most one per limited rule or slot.
        OfferClaims.Wanted claimed;
        while (true) {
            OfferClaims.Wanted wanted = OfferClaims.wantedBy(basis.rules(), priced.result(), month);
            OfferClaims.Lost lostNow = offerClaims.claimAllOrNone(quote.cart().customerId(), wanted, redemptionId);
            if (lostNow.nothing()) {
                claimed = wanted;
                break;
            }
            // Losing a claim is not an error: re-price without it (CUSTOMER_LIMIT_REACHED / CONDITION_NOT_MET).
            lost.addAll(lostNow.limitedRules());
            if (!lostNow.visitSlots().isEmpty()) {
                SortedSet<Integer> taken = new TreeSet<>(basis.customer().takenVisitSlots());
                taken.addAll(lostNow.visitSlots());
                basis = basis.withCustomer(basis.customer().withTakenVisitSlots(taken));
            }
            priced = pricer.price(basis, lost);
            changed = true;
        }

        // Any price that differs from the stored quote becomes a quote of its own, so it can be replayed (D4).
        UUID pricedQuoteId = changed ? pricer.store(basis, lost, priced) : quoteId;
        PricingResult r = priced.result();
        RedemptionResponse response = new RedemptionResponse(redemptionId, "PENDING_PAYMENT", r.totalMinor(),
                r.trace(), now.at().plus(RESERVATION));
        // Only one n can hold for a price (confirmed + 1 == n), so at most one slot is claimed.
        Integer slot = claimed.visitSlots().isEmpty() ? null : claimed.visitSlots().first();
        redemptions.complete(new Completion(redemptionId, pricedQuoteId, response.reservedUntil(), r.totalMinor(),
                write(r.lines()), write(r.trace()), write(new ArrayList<>(claimed.limits().keySet())),
                slot == null ? null : month.toString(), slot, write(response)));
        return response;
    }

    /** The quote's taken slots plus every visit number already confirmed or held now. */
    private static CustomerContext withSlotsTakenSince(CustomerContext atQuote, CustomerContext now) {
        SortedSet<Integer> taken = new TreeSet<>(atQuote.takenVisitSlots());
        taken.addAll(now.takenVisitSlots());
        for (int n = 1; n <= now.confirmedOrdersThisMonth(); n++) {
            taken.add(n);
        }
        return atQuote.withTakenVisitSlots(taken);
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
     * One transaction: claims CONFIRMED, visit counted, redemption CONFIRMED. If any claim is no longer
     * held unexpired by this redemption, or this order is no longer the Nth visit it was priced as,
     * nothing changes and the client gets 409.
     */
    @Transactional
    public Confirmation confirm(UUID redemptionId) {
        LockedRedemption r = redemptions.lockForConfirm(redemptionId)
                .orElseThrow(() -> new NotFoundException("redemption " + redemptionId + " not found"));
        if ("CONFIRMED".equals(r.status())) {
            return new Confirmation("CONFIRMED");   // a retried confirm changes nothing twice
        }
        if ("EXPIRED".equals(r.status()) || !r.live()
                || limits.confirm(r.customerId(), r.claimedLimitKeysJson(), redemptionId) != r.claimedCount()) {
            throw expired();
        }
        if (r.claimedVisitSlot() == null) {
            visits.recordConfirmedOrder(r.customerId());
        } else {
            YearMonth month = YearMonth.parse(r.claimedVisitMonth());
            int n = r.claimedVisitSlot();
            if (slots.confirm(r.customerId(), month, n, redemptionId) != 1) {
                throw expired();
            }
            // Another order (one without an Nth-visit price) may have been confirmed first and become visit n.
            if (!visits.recordNthVisit(r.customerId(), month, n)) {
                throw new ConflictException("VISIT_SLOT_TAKEN",
                        "another order became visit " + n + " first; redeem again for an up-to-date price");
            }
        }
        redemptions.markConfirmed(redemptionId);
        return new Confirmation("CONFIRMED");
    }

    private static ConflictException expired() {
        return new ConflictException("RESERVATION_EXPIRED", "reservation expired; create a new redemption to get a fresh price");
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialise " + value.getClass().getSimpleName(), e);
        }
    }
}
