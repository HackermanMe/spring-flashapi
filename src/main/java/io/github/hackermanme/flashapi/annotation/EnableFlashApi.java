package io.github.hackermanme.flashapi.annotation;

import io.github.hackermanme.flashapi.autoconfigure.FlashAutoConfiguration;
import org.springframework.context.annotation.DeferredImportSelector;
import org.springframework.context.annotation.Import;
import org.springframework.core.type.AnnotationMetadata;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Activates FlashAPI auto-configuration.
 * Place on your @SpringBootApplication class.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import(EnableFlashApi.Deferred.class)
public @interface EnableFlashApi {

    /**
     * Base packages to scan for @FlashEntity classes.
     * Defaults to the package of the annotated class.
     */
    String[] basePackages() default {};

    /**
     * URL prefix for all generated endpoints.
     */
    String basePath() default "/api";

    /** Imported after the application's own beans, so that they replace the defaults. */
    class Deferred implements DeferredImportSelector {
        @Override
        public String[] selectImports(AnnotationMetadata importingClass) {
            return new String[]{FlashAutoConfiguration.class.getName()};
        }
    }
}
