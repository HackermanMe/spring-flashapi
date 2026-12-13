package com.example.minimal;

import io.github.hackermanme.flashapi.annotation.FlashEntity;
import jakarta.persistence.Basic;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;

import java.time.LocalDateTime;

@Entity
@FlashEntity(softDelete = true)
public class Author {
    @Id
    @GeneratedValue
    Long id;
    String name;
    @Basic(fetch = FetchType.LAZY)
    String biography;
    LocalDateTime deletedAt;
}
