package com.aptos.promo.api;

import com.aptos.promo.application.QuoteService;
import com.aptos.promo.application.Replay;
import com.aptos.promo.application.ReplayService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
public class QuoteController {

    private final QuoteService quotes;
    private final ReplayService replays;

    public QuoteController(QuoteService quotes, ReplayService replays) {
        this.quotes = quotes;
        this.replays = replays;
    }

    @PostMapping("/quotes")
    public QuoteResponse quote(@RequestBody QuoteRequest request) {
        List<String> errors = CartValidator.validate(request);
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
        return QuoteResponse.of(quotes.quote(request.toCart()));
    }

    @GetMapping("/quotes/{id}/replay")
    public Replay replay(@PathVariable UUID id) {
        return replays.replay(id);
    }
}
