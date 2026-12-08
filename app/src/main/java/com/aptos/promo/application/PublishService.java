package com.aptos.promo.application;

import com.aptos.promo.persistence.ActivePointer;
import com.aptos.promo.persistence.RuleSetRepository;
import com.aptos.promo.persistence.StoredRuleSet;
import com.aptos.promo.pricing.compile.RuleCompiler;
import com.aptos.promo.pricing.trace.ResultHasher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rule-set drafts and atomic publish. Every check that can fail (parse, validate, compile) runs
 * before anything is written, so a bad rule set returns 422 and changes nothing.
 */
@Service
public class PublishService {

    private final RuleSetRepository repository;

    public PublishService(RuleSetRepository repository) {
        this.repository = repository;
    }

    /** @throws com.aptos.promo.pricing.compile.InvalidRuleSetException with every error; nothing is stored */
    public long createDraft(String ruleSetJson, String createdBy) {
        RuleCompiler.compile(0, ruleSetJson);
        return repository.insertDraft(ruleSetJson, ResultHasher.sha256(ruleSetJson), createdBy);
    }

    /**
     * One transaction: mark PUBLISHED, move the pointer (effective in 2 s, database clock), NOTIFY.
     * The notification is delivered only on commit, so no replica hears of a version that rolled back.
     */
    @Transactional
    public ActivePointer publish(long versionId) {
        StoredRuleSet draft = repository.find(versionId)
                .orElseThrow(() -> new NotFoundException("rule-set version " + versionId + " not found"));
        if (draft.isPublished()) {
            throw new ConflictException("ALREADY_PUBLISHED", "rule-set version " + versionId + " is already published");
        }
        RuleCompiler.compile(versionId, draft.content());   // compile again: what goes live must compile now
        if (!repository.markPublished(versionId)) {
            throw new ConflictException("ALREADY_PUBLISHED", "rule-set version " + versionId + " was published concurrently");
        }
        ActivePointer pointer = repository.movePointer(versionId);
        repository.notifyPublished(versionId);
        return pointer;
    }
}
