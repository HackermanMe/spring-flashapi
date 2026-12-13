package com.example.hardening;

import io.github.hackermanme.flashapi.service.GenericCrudService;
import io.github.hackermanme.flashapi.annotation.FlashCounter;
import io.github.hackermanme.flashapi.annotation.FlashEntity;
import io.github.hackermanme.flashapi.annotation.FlashReadOnly;
import io.github.hackermanme.flashapi.hooks.FlashBeforeCreate;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

final class LifecycleFixtures {

    private LifecycleFixtures() {}

    @Entity(name = "Gizmo")
    @FlashEntity
    public static class Gizmo {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String name;
    }

    /** Transactional, so Spring hands out a subclass proxy: the usual shape of a real hook bean. */
    @Component
    @Transactional
    public static class GizmoHooks {
        @FlashBeforeCreate
        public void check(Object entity, HttpServletRequest request) {
            if (!(entity instanceof Gizmo gizmo)) return;
            if ("reject".equals(gizmo.name)) throw new IllegalArgumentException("gizmo rejected");
            if ("forbidden".equals(gizmo.name)) throw new SecurityException("not your gizmo");
        }
    }

    /** Uses the service that runs the hooks: the two beans depend on each other. */
    @Component
    public static class GizmoReader {
        private final GenericCrudService service;

        public GizmoReader(GenericCrudService service) {
            this.service = service;
        }

        @FlashBeforeCreate
        public void check(Object entity, HttpServletRequest request) {
            if (entity instanceof Gizmo gizmo && service != null && "circular".equals(gizmo.name)) {
                throw new IllegalArgumentException("gizmo refused by the circular hook");
            }
        }
    }

    @Entity(name = "Post")
    @FlashEntity
    public static class Post {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String title;
        @FlashReadOnly
        @FlashCounter(source = Reply.class, relation = "post")
        private int replies;
    }

    @Entity(name = "Reply")
    @FlashEntity(softDelete = true)
    public static class Reply {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        @ManyToOne(fetch = FetchType.LAZY)
        private Post post;
        private Instant deletedAt;
    }

    @Entity(name = "Shelf")
    @FlashEntity(lookupField = "label", importable = true)
    public static class Shelf {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String label;
        private Integer width;
        @ManyToOne(fetch = FetchType.LAZY)
        private Post post;
    }

    @Entity(name = "Signal")
    @FlashEntity(webhook = true)
    public static class Signal {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String title;
    }

    @Entity(name = "Wide")
    @FlashEntity
    public static class Wide {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String f01, f02, f03, f04, f05, f06, f07, f08, f09, f10, f11, f12, f13;
    }

    @Entity(name = "Throttled")
    @FlashEntity(rateLimit = true, rateLimitRequests = 100, rateLimitWindow = 1)
    public static class Throttled {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
    }
}
