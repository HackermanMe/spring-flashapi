package com.example.stats;

import io.github.hackermanme.flashapi.annotation.EnableFlashApi;
import io.github.hackermanme.flashapi.annotation.FlashEntity;
import io.github.hackermanme.flashapi.annotation.FlashHidden;
import io.github.hackermanme.flashapi.annotation.FlashSecured;
import io.github.hackermanme.flashapi.annotation.FlashWriteOnly;
import jakarta.persistence.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@SpringBootApplication
@EnableCaching
@EnableFlashApi
public class StatsApp {

    @Bean
    SecurityFilterChain open(HttpSecurity http) throws Exception {
        return http.csrf(csrf -> csrf.disable()).authorizeHttpRequests(all -> all.anyRequest().permitAll()).build();
    }

    public enum Status { PAID, LATE }

    @Entity(name = "Shop")
    @FlashEntity
    public static class Shop {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String name;
    }

    @Entity(name = "Sale")
    @FlashEntity(tenantField = "tenantId", softDelete = true, cache = true)
    @FlashSecured(roles = "authenticated")
    public static class Sale {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String tenantId;
        @Enumerated(EnumType.STRING)
        private Status status;
        private BigDecimal total;
        private int units;
        private Float weight;
        private LocalDate soldOn;
        private LocalDateTime paidAt;
        private Instant sentAt;
        @FlashHidden
        private BigDecimal margin;
        @FlashWriteOnly
        private Integer pin;
        @Lob
        private String terms;
        @ManyToOne(fetch = FetchType.LAZY)
        private Shop shop;
        private Instant deletedAt;
    }

    /** The application answers the list itself, with rules FlashAPI does not know. */
    @Entity(name = "Passage")
    @FlashEntity
    public static class Passage {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String page;
    }

    @RestController
    static class Passages {
        @GetMapping("/api/passages")
        List<String> mine() {
            return List.of();
        }
    }
}
