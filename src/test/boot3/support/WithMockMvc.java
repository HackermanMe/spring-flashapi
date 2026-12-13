package support;

import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.core.annotation.AliasFor;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** {@code @AutoConfigureMockMvc}, which Spring Boot 4 moved to another package. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@AutoConfigureMockMvc
public @interface WithMockMvc {

    @AliasFor(annotation = AutoConfigureMockMvc.class)
    boolean addFilters() default true;
}
