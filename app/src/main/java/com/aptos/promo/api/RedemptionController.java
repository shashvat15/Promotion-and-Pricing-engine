package com.aptos.promo.api;

import com.aptos.promo.application.Confirmation;
import com.aptos.promo.application.RedemptionResponse;
import com.aptos.promo.application.RedemptionService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
public class RedemptionController {

    public record RedeemRequest(UUID quoteId) {
    }

    static final int MAX_KEY_LENGTH = 200;

    private final RedemptionService redemptions;

    public RedemptionController(RedemptionService redemptions) {
        this.redemptions = redemptions;
    }

    /** A repeated Idempotency-Key gets the same status and body as the first call. */
    @PostMapping("/redemptions")
    @ResponseStatus(HttpStatus.CREATED)
    public RedemptionResponse redeem(@RequestHeader("Idempotency-Key") String idempotencyKey,
                                     @RequestBody RedeemRequest request) {
        if (idempotencyKey.isBlank() || idempotencyKey.length() > MAX_KEY_LENGTH || request.quoteId() == null) {
            throw new InvalidRequestException(List.of(
                    "Idempotency-Key: 1 to " + MAX_KEY_LENGTH + " characters; quoteId: required"));
        }
        return redemptions.redeem(idempotencyKey, request.quoteId());
    }

    @PostMapping("/redemptions/{id}/confirm")
    public Confirmation confirm(@PathVariable UUID id) {
        return redemptions.confirm(id);
    }
}
