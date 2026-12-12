package io.github.hackermanme.flashapi.idempotency;

import io.github.hackermanme.flashapi.exception.ErrorMessages;
import io.github.hackermanme.flashapi.exception.ProblemWriter;
import org.springframework.context.MessageSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.hackermanme.flashapi.tenant.TenantResolver;
import jakarta.persistence.EntityManager;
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
@AutoConfigurationPackage(basePackageClasses = IdempotencyRecord.class)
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

    @Bean
    public IdempotencyService idempotencyService(EntityManager entityManager,
                                                 ObjectMapper objectMapper,
                                                 IdempotencyProperties properties) {
        // built here: the application's repository scan does not cover this package
        IdempotencyRepository repository =
                new JpaRepositoryFactory(entityManager).getRepository(IdempotencyRepository.class);
        return new IdempotencyService(repository, objectMapper, properties);
    }

    @Bean
    public IdempotencyInterceptor idempotencyInterceptor(IdempotencyService service,
                                                         ObjectProvider<TenantResolver> tenantResolver,
                                                         EntityManager entityManager, ProblemWriter problems) {
        return new IdempotencyInterceptor(service, tenantResolver, entityManager, problems);
    }

    @Bean
    ProblemWriter flashProblemWriter(MessageSource messages, ObjectMapper json) {
        return new ProblemWriter(new ErrorMessages(messages), json);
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
