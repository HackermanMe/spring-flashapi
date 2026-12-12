package io.github.hackermanme.flashapi.ratelimit.jdbc;

import io.github.hackermanme.flashapi.ratelimit.RateLimitStore;
import jakarta.persistence.EntityManager;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

/** Apart, so that the table only exists in the applications that use it. */
@Configuration
@ConditionalOnProperty(name = "flashapi.rate-limit.store", havingValue = "jdbc")
@AutoConfigurationPackage(basePackageClasses = RateLimitWindow.class)
public class JdbcRateLimitConfiguration {

    @Bean
    @ConditionalOnMissingBean(RateLimitStore.class)
    public JdbcRateLimitStore flashJdbcRateLimitStore(EntityManager entityManager,
                                                      PlatformTransactionManager transactionManager) {
        return new JdbcRateLimitStore(entityManager, transactionManager);
    }
}
