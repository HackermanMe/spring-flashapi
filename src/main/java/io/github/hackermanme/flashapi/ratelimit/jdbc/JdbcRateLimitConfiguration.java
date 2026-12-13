package io.github.hackermanme.flashapi.ratelimit.jdbc;

import org.springframework.orm.jpa.SharedEntityManagerCreator;
import jakarta.persistence.EntityManagerFactory;
import io.github.hackermanme.flashapi.ratelimit.RateLimitStore;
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
    public JdbcRateLimitStore flashJdbcRateLimitStore(EntityManagerFactory entityManagerFactory,
                                                      PlatformTransactionManager transactionManager) {
        return new JdbcRateLimitStore(
                SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory), transactionManager);
    }
}
