package com.aptos.promo.api;

import com.aptos.promo.application.PublishService;
import com.aptos.promo.persistence.ActivePointer;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
public class RuleSetController {

    public record Created(long version) {
    }

    public record Published(long version, Instant effectiveAt) {
    }

    private final PublishService publishing;

    public RuleSetController(PublishService publishing) {
        this.publishing = publishing;
    }

    /** The body is taken as raw text so the rule parser can report every error with its JSON path. */
    @PostMapping(value = "/rule-sets", consumes = "application/json")
    @ResponseStatus(HttpStatus.CREATED)
    public Created create(@RequestBody String ruleSetJson,
                          @RequestHeader(value = "X-User", defaultValue = "marketing") String user) {
        return new Created(publishing.createDraft(ruleSetJson, user));
    }

    @PostMapping("/rule-sets/{version}/publish")
    public Published publish(@PathVariable long version) {
        ActivePointer pointer = publishing.publish(version);
        return new Published(pointer.versionId(), pointer.effectiveAt());
    }
}
