package com.example.legacy;

import io.github.hackermanme.flashapi.registry.EntityScanner;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RemovedAnnotationTest {

    /** Silently ignoring it would drop the isolation between tenants. */
    @Test
    void anEntityStillCarryingARemovedAnnotationStopsTheStartup() {
        assertThatThrownBy(() -> EntityScanner.findEntities("com.example.legacy"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Legacy").hasMessageContaining("@FlashMultiTenant")
                .hasMessageContaining("@FlashEntity(tenantField");
    }
}
