package com.aptos.promo.application;

import com.aptos.promo.persistence.RedemptionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Marks overdue PENDING_PAYMENT redemptions EXPIRED, for reporting only. Correctness does not depend
 * on it: an expired claim is reclaimable by the next upsert, and confirm checks expiry itself.
 * Safe to run on every replica at once: it is one idempotent UPDATE.
 */
@Component
public class ReservationExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(ReservationExpiryJob.class);

    private final RedemptionRepository redemptions;

    public ReservationExpiryJob(RedemptionRepository redemptions) {
        this.redemptions = redemptions;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void markExpired() {
        int expired = redemptions.expireOverdue();
        if (expired > 0) {
            log.info("marked {} redemptions EXPIRED", expired);
        }
    }
}
