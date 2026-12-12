package com.example.hardening;

import io.github.hackermanme.flashapi.annotation.FlashEntity;
import io.github.hackermanme.flashapi.annotation.FlashHidden;
import io.github.hackermanme.flashapi.annotation.FlashSecured;
import io.github.hackermanme.flashapi.annotation.FlashWriteOnly;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;

import java.time.Instant;

final class Fixtures {

    private Fixtures() {}

    @Entity(name = "Note")
    @FlashEntity(softDelete = true, audit = true)
    @FlashSecured(roles = "authenticated", ownerField = "ownerId", ownerAdminRoles = {"ADMIN"})
    public static class Note {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String title;
        private String ownerId;
        private Instant deletedAt;
    }

    @Entity(name = "Document")
    @FlashEntity(tenantField = "tenantId", softDelete = true, audit = true, cache = true)
    public static class Document {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String name;
        private String tenantId;
        private Instant deletedAt;
    }

    @Entity(name = "Attachment")
    @FlashEntity(tenantField = "tenantId")
    public static class Attachment {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String name;
        private String tenantId;
        @ManyToOne(fetch = FetchType.LAZY)
        private Document document;
    }

    @Entity(name = "Folder")
    @FlashEntity(cache = true)
    public static class Folder {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String name;
        @ManyToOne(fetch = FetchType.LAZY)
        private Document document;
    }

    @Entity(name = "Account")
    @FlashEntity
    public static class Account {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String login;
        @FlashWriteOnly
        private String password;
        @FlashHidden
        private String apiToken;
    }

    @Entity(name = "Payroll")
    @FlashEntity
    @FlashSecured(roles = "ADMIN")
    public static class Payroll {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String amount;
    }

    @Entity(name = "Team")
    @FlashEntity
    public static class Team {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String name;
        @ManyToOne(fetch = FetchType.LAZY)
        private Payroll payroll;
        @ManyToOne(fetch = FetchType.LAZY)
        private Account account;
    }

    @Entity(name = "Ledger")
    @FlashEntity
    public static class Ledger {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        Long id;
        String memo;
        Integer amount;
    }

    @Entity(name = "Quota")
    @FlashEntity(tenantField = "tenantId", maxRecords = 1)
    public static class Quota {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String tenantId;
    }

    @Entity(name = "Slot")
    @FlashEntity(softDelete = true, maxRecords = 1)
    public static class Slot {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String name;
        private Instant deletedAt;
    }

    @Entity(name = "Setting")
    @FlashEntity(cache = true, cacheTtl = 1)
    public static class Setting {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;
        private String name;
    }
}
