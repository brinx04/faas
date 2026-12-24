package com.example.faas;

import java.time.Duration;

import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/** One real Redis for the whole test run. */
final class TestRedis {

    private static final GenericContainer<?> CONTAINER =
            new GenericContainer<>(DockerImageName.parse("redis:8.12-alpine")).withExposedPorts(6379);

    static {
        CONTAINER.start();
    }

    private TestRedis() {
    }

    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", CONTAINER::getHost);
        registry.add("spring.data.redis.port", CONTAINER::getFirstMappedPort);
        // Keeps these sandboxes apart from a copy of the service running on the same machine.
        registry.add("faas.sandbox.group", () -> "faas-test");
    }

    /** An empty store on database 1, so that it shares nothing with the application under test. */
    static StringRedisTemplate empty() {
        RedisStandaloneConfiguration config =
                new RedisStandaloneConfiguration(CONTAINER.getHost(), CONTAINER.getFirstMappedPort());
        config.setDatabase(1);
        LettuceConnectionFactory factory = new LettuceConnectionFactory(config);
        factory.afterPropertiesSet();
        factory.start();
        StringRedisTemplate redis = new StringRedisTemplate(factory);
        redis.execute((org.springframework.data.redis.core.RedisCallback<Object>) c -> {
            c.serverCommands().flushDb();
            return null;
        });
        return redis;
    }

    static JobLimits limits(int capacity) {
        return new JobLimits(capacity, 1_000, 1_000, 60, 5, Duration.ofHours(1));
    }

    static JobStore store(StringRedisTemplate redis, int capacity) {
        JobStore store = new JobStore(redis, limits(capacity));
        store.createGroup();
        return store;
    }
}
