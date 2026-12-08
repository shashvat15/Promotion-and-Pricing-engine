package com.aptos.promo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * No Clock bean on purpose: every time that matters (quote time, version in force, limit expiry)
 * is the database's now(), so replicas with skewed clocks still agree (D43).
 */
@SpringBootApplication
@EnableScheduling   // the 1-minute reservation expiry job
public class PromoApplication {

    public static void main(String[] args) {
        SpringApplication.run(PromoApplication.class, args);
    }
}
