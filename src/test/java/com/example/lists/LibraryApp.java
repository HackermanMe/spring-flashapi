package com.example.lists;

import io.github.hackermanme.flashapi.annotation.EnableFlashApi;
import io.github.hackermanme.flashapi.annotation.FlashEntity;
import io.github.hackermanme.flashapi.annotation.FlashService;
import io.github.hackermanme.flashapi.service.FlashCrudOperations;
import io.github.hackermanme.flashapi.service.FlashEventBroadcaster;
import jakarta.persistence.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/** Records that hold lists of plain values, which Hibernate only reads when they are asked for. */
@SpringBootApplication
@EnableFlashApi
public class LibraryApp {

    static final List<String> EVENTS = new CopyOnWriteArrayList<>();

    @Bean
    SecurityFilterChain open(HttpSecurity http) throws Exception {
        return http.csrf(csrf -> csrf.disable()).authorizeHttpRequests(all -> all.anyRequest().permitAll()).build();
    }

    @Bean
    FlashEventBroadcaster events() {
        return (entity, event, data) -> EVENTS.add(event + " " + data);
    }

    @Entity(name = "Book")
    @FlashEntity(webhook = true, trackFields = true)
    public static class Book {
        @Id @GeneratedValue Long id;
        String title;
        @ElementCollection List<String> tags;
        @ElementCollection Map<String, String> names;
    }

    /** Stays in the database when it is deleted. */
    @Entity(name = "Letter")
    @FlashEntity(webhook = true, softDelete = true)
    public static class Letter {
        @Id @GeneratedValue Long id;
        String title;
        @ElementCollection List<String> tags;
        java.time.LocalDateTime deletedAt;
    }

    @Entity(name = "Loan")
    @FlashEntity
    public static class Loan {
        @Id @GeneratedValue Long id;
        @ManyToOne(fetch = FetchType.LAZY) Book book;
    }

    /** Read and written by a service of the application. */
    @Entity(name = "Chart")
    @FlashEntity(webhook = true)
    public static class Chart {
        @Id @GeneratedValue Long id;
        String title;
        @ElementCollection List<String> tags;
    }

    @Service
    @FlashService(Chart.class)
    @Transactional
    public static class Charts implements FlashCrudOperations<Chart, Long> {

        @PersistenceContext EntityManager em;

        @Override
        public Page<Chart> list(Pageable pageable, Map<String, String> filters) {
            return new PageImpl<>(em.createQuery("select c from Chart c order by c.id", Chart.class).getResultList());
        }

        @Override
        public Optional<Chart> findById(Long id) {
            return Optional.ofNullable(em.find(Chart.class, id));
        }

        @Override
        public Chart create(Map<String, Object> data) {
            Chart chart = new Chart();
            chart.title = (String) data.get("title");
            em.persist(chart);
            return chart;
        }

        @Override
        public Optional<Chart> update(Long id, Map<String, Object> data) {
            Optional<Chart> chart = findById(id);
            chart.ifPresent(found -> found.title = (String) data.get("title"));
            return chart;
        }

        @Override
        public boolean delete(Long id) {
            findById(id).ifPresent(em::remove);
            return true;
        }
    }
}
