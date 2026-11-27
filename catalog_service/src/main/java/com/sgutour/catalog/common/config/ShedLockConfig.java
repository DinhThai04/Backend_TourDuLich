package com.sgutour.catalog.common.config;

import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.redis.spring.RedisLockProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;

import java.util.Optional;

@Configuration
public class ShedLockConfig {

    @Bean
    @ConditionalOnBean(RedisConnectionFactory.class)
    @ConditionalOnProperty(name = "app.shedlock.enabled", havingValue = "true", matchIfMissing = true)
    public LockProvider redisLockProvider(RedisConnectionFactory connectionFactory) {
        return new RedisLockProvider(connectionFactory, "catalog-service");
    }

    @Bean
    @ConditionalOnMissingBean(LockProvider.class)
    public LockProvider fallbackNoOpLockProvider() {
        return lockConfiguration -> Optional.of(() -> { });
    }
}
