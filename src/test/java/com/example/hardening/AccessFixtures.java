package com.example.hardening;

import io.github.hackermanme.flashapi.annotation.FlashAudit;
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

    /** Everything optional turned off; rate limited to prove the global switch. */
    @Entity(name = "Discreet")
    @FlashEntity(export = false, bulk = false, websocket = false, rateLimit = true, rateLimitRequests = 2)
    @FlashAudit(enabled = false)
    public static class Discreet {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String name;
    }

    @Entity(name = "Archive")
    @FlashEntity(readonly = true, softDelete = true)
    public static class Archive {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private Instant deletedAt;
    }

    /** Written by an application service in ExtensionPointsTest. */
    @Entity(name = "Shipment")
    @FlashEntity(tenantField = "tenantId")
    public static class Shipment {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        Long id;
        String label;
        String tenantId;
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
