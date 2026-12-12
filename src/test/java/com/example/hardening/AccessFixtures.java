package com.example.hardening;

import io.github.hackermanme.flashapi.annotation.FlashEntity;
import io.github.hackermanme.flashapi.annotation.FlashSecured;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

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
