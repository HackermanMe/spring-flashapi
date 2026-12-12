package com.example.hardening;

import io.github.hackermanme.flashapi.annotation.FlashEntity;
import io.github.hackermanme.flashapi.annotation.FlashSecured;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;

import java.time.Instant;

final class AccessFixtures {

    private AccessFixtures() {}

    /** Readable by any user, exportable by admins only. */
    @Entity(name = "Statement")
    @FlashEntity
    @FlashSecured(roles = "authenticated", export = "ADMIN")
    public static class Statement {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String title;
    }

    /** The export role alone does not give access to data the user cannot read. */
    @Entity(name = "Margin")
    @FlashEntity
    @FlashSecured(roles = "ADMIN", export = "USER")
    public static class Margin {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String label;
    }

    /** Partitioned by site below the tenant; cached to prove the cache honours the scope. */
    @Entity(name = "Visit")
    @FlashEntity(scopeField = "siteId", softDelete = true, audit = true, cache = true)
    public static class Visit {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String label;
        private String siteId;
        private Instant deletedAt;
    }

    @Entity(name = "VisitNote")
    @FlashEntity
    public static class VisitNote {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String text;
        @ManyToOne(fetch = FetchType.LAZY)
        private Visit visit;
    }

    /** One permission per operation. */
    @Entity(name = "Invoice")
    @FlashEntity
    @FlashSecured(read = "INVOICE_READ", create = "INVOICE_CREATE", update = "INVOICE_UPDATE",
            delete = "INVOICE_DELETE", export = "INVOICE_EXPORT")
    public static class Invoice {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String label;
    }
}
