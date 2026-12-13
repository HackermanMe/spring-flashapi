package io.github.hackermanme.flashapi.idempotency;

import org.springframework.orm.jpa.SharedEntityManagerCreator;
import jakarta.persistence.EntityManagerFactory;
import io.github.hackermanme.flashapi.json.Json;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import io.github.hackermanme.flashapi.exception.ErrorMessages;
import io.github.hackermanme.flashapi.exception.ProblemWriter;
import org.springframework.context.MessageSource;
import io.github.hackermanme.flashapi.tenant.TenantResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.concurrent.TimeUnit;

@Configuration
@ConditionalOnProperty(prefix = "flashapi.idempotency", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(IdempotencyProperties.class)
@EnableScheduling
public class IdempotencyAutoConfiguration implements WebMvcConfigurer {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyAutoConfiguration.class);

    private final ObjectProvider<IdempotencyService> idempotencyService;
    private final ObjectProvider<IdempotencyInterceptor> idempotencyInterceptor;

    public IdempotencyAutoConfiguration(ObjectProvider<IdempotencyService> idempotencyService,
                                        ObjectProvider<IdempotencyInterceptor> idempotencyInterceptor,
                                        IdempotencyProperties properties) {
        this.idempotencyService = idempotencyService;
        this.idempotencyInterceptor = idempotencyInterceptor;
        log.info("FlashAPI Idempotency enabled (TTL: {}h, cleanup: every {}h)",
            properties.getTtlHours(), properties.getCleanupIntervalHours());
    }

    /** Apart, so that the table only exists in the applications that use it. Only processed with the outer class. */
    @ConditionalOnProperty(name = "flashapi.idempotency.store", havingValue = "jpa", matchIfMissing = true)
    @AutoConfigurationPackage(basePackageClasses = IdempotencyRecord.class)
    static class JpaStoreConfiguration {

        @Bean
        @ConditionalOnMissingBean(IdempotencyStore.class)
        JpaIdempotencyStore flashJpaIdempotencyStore(EntityManagerFactory entityManagerFactory) {
            // built here: the application's repository scan does not cover this package
            return new JpaIdempotencyStore(
                    new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory)).getRepository(IdempotencyRepository.class));
        }
    }

    @Bean
    public IdempotencyService idempotencyService(ObjectProvider<IdempotencyStore> store,
                                                 IdempotencyProperties properties) {
        return new IdempotencyService(store.getIfAvailable(() -> {
            throw new IllegalStateException("FlashAPI: flashapi.idempotency.store="
                    + properties.getStore().name().toLowerCase(java.util.Locale.ROOT)
                    + " needs spring-boot-starter-data-redis");
        }), Json.MAPPER, properties);
    }

    @Bean
    public IdempotencyInterceptor idempotencyInterceptor(IdempotencyService service,
                                                         ObjectProvider<TenantResolver> tenantResolver,
                                                         EntityManagerFactory entityManagerFactory,
                                                         ProblemWriter problems) {
        return new IdempotencyInterceptor(service, tenantResolver,
                SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory), problems);
    }

    @Bean
    ProblemWriter flashProblemWriter(MessageSource messages) {
        return new ProblemWriter(new ErrorMessages(messages), Json.MAPPER);
    }

    @Bean
    public FilterRegistrationBean<IdempotencyFilter> idempotencyFilter(IdempotencyProperties properties,
                                                                       ProblemWriter problems) {
        var registration = new FilterRegistrationBean<>(new IdempotencyFilter(properties.getMaxBodySize(), problems));
        registration.setOrder(0); // after Spring Security (-100)
        return registration;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(idempotencyInterceptor.getObject());
    }

    @Scheduled(fixedRateString = "${flashapi.idempotency.cleanup-interval-hours:6}", timeUnit = TimeUnit.HOURS)
    public void cleanupExpiredKeys() {
        idempotencyService.getObject().cleanupExpired();
    }
}
