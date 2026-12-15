package com.example.custom;

import io.github.hackermanme.flashapi.annotation.EnableFlashApi;
import io.github.hackermanme.flashapi.annotation.FlashEntity;
import io.github.hackermanme.flashapi.annotation.FlashHidden;
import io.github.hackermanme.flashapi.annotation.FlashReadOnly;
import io.github.hackermanme.flashapi.annotation.FlashWriteOnly;
import io.github.hackermanme.flashapi.annotation.FlashRoute;
import io.github.hackermanme.flashapi.annotation.FlashSecured;
import io.github.hackermanme.flashapi.annotation.FlashService;
import io.github.hackermanme.flashapi.registry.CrudOperation;
import io.github.hackermanme.flashapi.service.FlashEventBroadcaster;
import io.github.hackermanme.flashapi.service.FlashOperations;
import io.github.hackermanme.flashapi.service.FlashWriteOperations;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;

/** An application that mixes its own routes and services with the generated ones. */
@SpringBootApplication
@EnableCaching
@EnableFlashApi
public class CustomApp {

    @Bean
    SecurityFilterChain open(HttpSecurity http) throws Exception {
        return http.csrf(csrf -> csrf.disable()).authorizeHttpRequests(a -> a.anyRequest().permitAll()).build();
    }

    /** Status only changes through the route that closes tickets. */
    @Entity(name = "Ticket")
    @FlashEntity(tenantField = "tenantId", cache = true, trackFields = true, maxRecords = 3)
    @FlashSecured(roles = "authenticated", update = "AGENT", ownerField = "owner", ownerAdminRoles = "CHIEF")
    public static class Ticket {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        public Long id;
        public String title;
        public String owner;
        public String tenantId;
        @FlashReadOnly
        public String status = "OPEN";
        @FlashHidden
        public String internalNote;
        @FlashWriteOnly
        public String pin;
    }

    /** Nothing generated: the application writes every route. */
    @Entity(name = "Vault")
    @FlashEntity(exclude = {"LIST", "READ", "CREATE", "UPDATE", "DELETE"}, audit = false, rateLimit = true, rateLimitRequests = 2)
    public static class Vault {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        public Long id;
        public String label;
    }

    /** Written by {@link Memos}, which uses the EntityManager itself. */
    @Entity(name = "Memo")
    @FlashEntity(trackFields = true)
    public static class Memo {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        public Long id;
        public String text;
    }

    /** Written by {@link Parcels}, which adds its rules to the generated writes. */
    @Entity(name = "Parcel")
    @FlashEntity
    public static class Parcel {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        public Long id;
        public String label;
        @FlashReadOnly
        public String reference;
    }

    @FlashService(Memo.class)
    @Component
    static class Memos implements FlashWriteOperations<Memo, Long> {
        private final EntityManager entityManager;

        Memos(EntityManager entityManager) {
            this.entityManager = entityManager;
        }

        @Override
        public Memo create(Map<String, Object> data) {
            Memo memo = new Memo();
            memo.text = (String) data.get("text");
            entityManager.persist(memo);
            if ("refused".equals(memo.text)) throw new IllegalArgumentException("refused");
            return memo;
        }

        @Override
        public Optional<Memo> update(Long id, Map<String, Object> data) {
            Memo memo = entityManager.find(Memo.class, id);
            memo.text = (String) data.get("text");
            return Optional.of(memo);
        }

        @Override
        public boolean delete(Long id) {
            entityManager.remove(entityManager.find(Memo.class, id));
            return true;
        }
    }

    @FlashService(Parcel.class)
    @Component
    static class Parcels implements FlashWriteOperations<Parcel, Long> {
        private final FlashOperations flash;

        Parcels(FlashOperations flash) {
            this.flash = flash;
        }

        @Override
        public Parcel create(Map<String, Object> data) {
            return flash.create(Parcel.class, data, parcel -> parcel.reference = "P-" + parcel.label);
        }

        @Override
        public Optional<Parcel> update(Long id, Map<String, Object> data) {
            return Optional.of(flash.update(Parcel.class, id, data));
        }

        @Override
        public boolean delete(Long id) {
            flash.delete(Parcel.class, id);
            return true;
        }
    }

    static class TooLate extends RuntimeException { }

    @RestController
    static class TicketRoutes {
        private final FlashOperations flash;

        TicketRoutes(FlashOperations flash) {
            this.flash = flash;
        }

        @FlashRoute(entity = Ticket.class, operation = CrudOperation.UPDATE)
        @PostMapping("/api/tickets/{id}/close")
        Ticket close(@PathVariable("id") Long id) {
            return flash.update(Ticket.class, id, Map.of(), ticket -> ticket.status = "CLOSED");
        }

        @FlashRoute(entity = Ticket.class, operation = CrudOperation.UPDATE)
        @PostMapping("/api/tickets/{id}/steal")
        Ticket steal(@PathVariable("id") Long id) {
            return flash.update(Ticket.class, id, Map.of(), ticket -> ticket.tenantId = "globex");
        }

        @FlashRoute(entity = Ticket.class, operation = CrudOperation.CREATE)
        @PostMapping("/api/tickets/quick")
        Ticket quick() {
            return flash.create(Ticket.class, Map.of("title", "quick", "tenantId", "evil"));
        }

        @FlashRoute(entity = Ticket.class, operation = CrudOperation.LIST)
        @GetMapping("/api/tickets/titles")
        List<String> titles() {
            return flash.list(Ticket.class, PageRequest.of(0, 10), Map.of()).map(t -> t.title).getContent();
        }

        @FlashRoute(entity = Ticket.class, operation = CrudOperation.LIST)
        @GetMapping("/api/tickets/later")
        Callable<List<String>> later() {
            return this::titles;
        }

        @FlashRoute(entity = Ticket.class, operation = CrudOperation.READ)
        @GetMapping("/api/tickets/{id}/raw")
        Ticket raw(@PathVariable("id") Long id) {
            return flash.find(Ticket.class, String.valueOf(id)).orElseThrow();
        }

        @FlashRoute(entity = Ticket.class, operation = CrudOperation.LIST)
        @GetMapping("/api/tickets/raw")
        List<Ticket> rawList() {
            return flash.list(Ticket.class, PageRequest.of(0, 10), Map.of()).getContent();
        }

        @FlashRoute(entity = Ticket.class, operation = CrudOperation.LIST)
        @GetMapping("/api/tickets/rawpage")
        Page<Ticket> rawPage() {
            return flash.list(Ticket.class, PageRequest.of(0, 10), Map.of());
        }

        @FlashRoute(entity = Ticket.class, operation = CrudOperation.READ)
        @GetMapping("/api/tickets/{id}/late")
        void late(@PathVariable("id") Long id) {
            throw new TooLate();
        }

        @ExceptionHandler(TooLate.class)
        ResponseEntity<String> tooLate() {
            return ResponseEntity.status(HttpStatus.GONE).body("too late");
        }

        /** Forgot the annotation: nobody knows the tenant. */
        @GetMapping("/plain/titles")
        List<String> unprotected() {
            return titles();
        }

        @FlashRoute(entity = Vault.class, operation = CrudOperation.CREATE)
        @PostMapping("/vault/open")
        Vault open() {
            return flash.create(Vault.class, Map.of("label", "v"));
        }

        @Transactional
        @PostMapping("/plain/boom")
        public void boom() {
            flash.create(Vault.class, Map.of("label", "lost"));
            throw new IllegalStateException("boom");
        }
    }

    @Component
    static class Events implements FlashEventBroadcaster {
        final List<String> heard = new CopyOnWriteArrayList<>();

        @Override
        public void broadcast(String entity, String eventType, Map<String, Object> data) {
            heard.add(entity + " " + eventType);
        }
    }
}
