package com.example.legacy;

import io.github.hackermanme.flashapi.annotation.FlashEntity;
import io.github.hackermanme.flashapi.annotation.FlashMultiTenant;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;

/** Scanned only by the test that expects the refusal. */
@Entity
@FlashEntity
@FlashMultiTenant
public class Legacy {
    @Id
    public Long id;
    public String tenantId;
}
