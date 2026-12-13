package com.example.minimal;

import io.github.hackermanme.flashapi.annotation.FlashEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;

import java.time.LocalDate;

@Entity
@FlashEntity(audit = true, trackFields = true, cache = true, rateLimit = true, importable = true)
public class Book {
    @Id
    @GeneratedValue
    Long id;
    @Column(nullable = false)
    String title;
    LocalDate published;
    @ManyToOne(fetch = FetchType.LAZY)
    Author author;
}
