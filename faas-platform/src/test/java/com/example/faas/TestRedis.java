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

    /** Set up like the real one, but small enough to fill in a test. */
    private static final GenericContainer<?> SMALL =
            new GenericContainer<>(DockerImageName.parse("redis:8.12-alpine")).withExposedPorts(6379)
                    .withCommand("redis-server", "--maxmemory", "20mb", "--maxmemory-policy", "noeviction");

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

    static void configureSmall(DynamicPropertyRegistry registry) {
        SMALL.start();
        registry.add("spring.data.redis.host", SMALL::getHost);
        registry.add("spring.data.redis.port", SMALL::getFirstMappedPort);
    }

    static StringRedisTemplate emptySmall() {
        SMALL.start();
        return empty(SMALL);
    }

    /** An empty store on database 1, so that it shares nothing with the application under test. */
    static StringRedisTemplate empty() {
        return empty(CONTAINER);
    }

    private static StringRedisTemplate empty(GenericContainer<?> container) {
        RedisStandaloneConfiguration config =
                new RedisStandaloneConfiguration(container.getHost(), container.getFirstMappedPort());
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
        return new JobLimits(capacity, capacity, capacity, 5, 1_000, 1_000, 60, Duration.ofHours(1), 40, 40, 75);
    }

    static JobStore store(StringRedisTemplate redis, int capacity) {
        return store(redis, limits(capacity));
    }

    static JobStore store(StringRedisTemplate redis, JobLimits limits) {
        JobStore store = new JobStore(redis, limits);
        store.createGroup();
        return store;
    }
}
