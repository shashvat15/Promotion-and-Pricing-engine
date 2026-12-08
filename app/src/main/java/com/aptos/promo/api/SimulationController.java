package com.aptos.promo.api;

import com.aptos.promo.application.Simulation;
import com.aptos.promo.application.SimulationService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

@RestController
public class SimulationController {

    /** {@code from} and {@code to} are optional; the default window is the last 7 days (database clock). */
    public record SimulationRequest(Long version, Instant from, Instant to) {
    }

    private final SimulationService simulations;

    public SimulationController(SimulationService simulations) {
        this.simulations = simulations;
    }

    @PostMapping("/simulations")
    public Simulation simulate(@RequestBody SimulationRequest request) {
        if (request.version() == null) {
            throw new InvalidRequestException(List.of("version: required"));
        }
        return simulations.simulate(request.version(), request.from(), request.to());
    }
}
