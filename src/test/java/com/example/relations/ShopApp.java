package com.example.relations;

import io.github.hackermanme.flashapi.annotation.EnableFlashApi;
import io.github.hackermanme.flashapi.annotation.FlashCounter;
import io.github.hackermanme.flashapi.annotation.FlashEntity;
import io.github.hackermanme.flashapi.annotation.FlashHidden;
import io.github.hackermanme.flashapi.annotation.FlashSecured;
import io.github.hackermanme.flashapi.annotation.FlashService;
import io.github.hackermanme.flashapi.service.FlashCrudOperations;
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
import java.util.Set;

/** Every relation is lazy: nothing is read before it is asked for. */
@SpringBootApplication
@EnableFlashApi
public class ShopApp {

    @Bean
    SecurityFilterChain open(HttpSecurity http) throws Exception {
        return http.csrf(csrf -> csrf.disable()).authorizeHttpRequests(all -> all.anyRequest().permitAll()).build();
    }

    @Entity(name = "Region")
    @FlashEntity
    public static class Region {
        @Id @GeneratedValue Long id;
        String name;
    }

    @Entity(name = "Label")
    @FlashEntity
    public static class Label {
        @Id @GeneratedValue Long id;
        String text;
    }

    @Entity(name = "Customer")
    @FlashEntity
    public static class Customer {
        @Id @GeneratedValue Long id;
        String name;
        @FlashHidden String rating;
        @FlashCounter(source = Order.class, relation = "customer") long orderCount;
        @ManyToOne(fetch = FetchType.LAZY) Region region;
        @OneToMany(mappedBy = "customer") List<Order> orders;
        @ManyToMany Set<Label> labels;
    }

    @Entity(name = "Invoice")
    @FlashEntity
    @FlashSecured(roles = "ADMIN")
    public static class Invoice {
        @Id @GeneratedValue Long id;
        String total;
    }

    @Entity(name = "Contract")
    @FlashEntity(tenantField = "tenantId")
    public static class Contract {
        @Id @GeneratedValue Long id;
        String terms;
        String tenantId;
    }

    @Entity(name = "Wish")
    @FlashEntity
    @FlashSecured(ownerField = "ownerId", ownerReads = true)
    public static class Wish {
        @Id @GeneratedValue Long id;
        String text;
        String ownerId;
    }

    @Entity(name = "ShopOrder")
    @FlashEntity(mcp = {"list", "read", "create", "update"})
    public static class Order {
        @Id @GeneratedValue Long id;
        String reference;
        @ManyToOne(fetch = FetchType.LAZY) Customer customer;
        @ManyToOne(fetch = FetchType.LAZY) Invoice invoice;
        @ManyToOne(fetch = FetchType.LAZY) Contract contract;
        @ManyToOne(fetch = FetchType.LAZY) Wish wish;
    }

    @Entity(name = "Person")
    @FlashEntity
    public static class Person {
        @Id String login;
    }

    /** Its owner is a relation. */
    @Entity(name = "Basket")
    @FlashEntity
    @FlashSecured(ownerField = "owner")
    public static class Basket {
        @Id @GeneratedValue Long id;
        String name;
        @ManyToOne(fetch = FetchType.LAZY) Person owner;
    }

    /** Read by a service of the application, which also writes when it reads. */
    @Entity(name = "Parcel")
    @FlashEntity
    public static class Parcel {
        @Id @GeneratedValue Long id;
        int views;
        @ManyToOne(fetch = FetchType.LAZY) Customer customer;
    }

    @Service
    @FlashService(Parcel.class)
    @Transactional
    public static class Parcels implements FlashCrudOperations<Parcel, Long> {

        @PersistenceContext EntityManager em;

        @Override
        @Transactional(readOnly = true)
        public Page<Parcel> list(Pageable pageable, Map<String, String> filters) {
            return new PageImpl<>(em.createQuery("select p from Parcel p order by p.id", Parcel.class).getResultList());
        }

        @Override
        public Optional<Parcel> findById(Long id) {
            Optional<Parcel> found = Optional.ofNullable(em.find(Parcel.class, id));
            found.ifPresent(parcel -> parcel.views++);
            return found;
        }

        @Override
        public Parcel create(Map<String, Object> data) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Parcel> update(Long id, Map<String, Object> data) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean delete(Long id) {
            throw new UnsupportedOperationException();
        }
    }
}
