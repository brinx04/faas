package com.example.faas;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Functions and their versions, in Redis. A version's code and classes never change. */
@Component
public class FunctionStore {

    /** A build only compiles, which has its own limit; this covers sending the classes back. */
    private static final int BUILD_TIMEOUT_SECONDS = 10;

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> DEPLOY = RedisScript.of(new ClassPathResource("redis/deploy.lua"), List.class);
    private static final RedisScript<Long> DELETE = RedisScript.of(new ClassPathResource("redis/delete.lua"), Long.class);

    private final StringRedisTemplate redis;
    private final JobLimits limits;

    public FunctionStore(StringRedisTemplate redis, JobLimits limits) {
        this.redis = redis;
        this.limits = limits;
    }

    public enum BuildStatus {
        BUILDING, READY, FAILED
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Version(String name, int version, BuildStatus status, String error, Instant createdAt) {
    }

    /** @param created false if the latest version already had this code */
    public record Deployment(Version version, boolean created) {
    }

    public Deployment deploy(String name, String code) {
        List<?> reply = redis.execute(DEPLOY, List.of(), name, code, JobStore.sha256(code), UUID.randomUUID().toString(),
                String.valueOf(limits.queueCapacity()), String.valueOf(limits.maxVersions()),
                String.valueOf(BUILD_TIMEOUT_SECONDS));
        switch ((String) reply.getFirst()) {
            case "FULL" -> throw new QueueFullException();
            case "LIMIT" -> throw new InvalidJobException(
                    "The limit of " + limits.maxVersions() + " function versions is reached. Delete a function first.");
            default -> {
                int version = Integer.parseInt((String) reply.get(1));
                return new Deployment(find(name, version).orElseThrow(), "ACCEPTED".equals(reply.getFirst()));
            }
        }
    }

    public Optional<Version> find(String name, int version) {
        List<Object> f = redis.opsForHash().multiGet("faas:function:" + name + ":" + version,
                List.of("status", "error", "createdAt"));
        return f.getFirst() == null ? Optional.empty()
                : Optional.of(new Version(name, version, BuildStatus.valueOf((String) f.get(0)), (String) f.get(1),
                        Instant.ofEpochMilli(Long.parseLong((String) f.get(2)))));
    }

    /** Oldest first. */
    public List<Version> versions(String name) {
        Object latest = redis.opsForHash().get("faas:function:" + name, "latest");
        List<Version> versions = new ArrayList<>();
        for (int v = 1; latest != null && v <= Integer.parseInt((String) latest); v++) {
            find(name, v).ifPresent(versions::add);
        }
        return versions;
    }

    /** Names with the version that is called by default, which is missing until a build succeeds. */
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> functions = new ArrayList<>();
        for (String name : redis.opsForZSet().reverseRange("faas:functions", 0, -1)) {
            Object active = redis.opsForHash().get("faas:function:" + name, "active");
            functions.add(active == null ? Map.of("name", name)
                    : Map.of("name", name, "activeVersion", Integer.valueOf((String) active)));
        }
        return functions;
    }

    public boolean delete(String name) {
        return redis.execute(DELETE, List.of(), name) == 1;
    }

    /** The built classes, or null if there is no such version. */
    byte[] classes(String name, String version) {
        Object classes = redis.opsForHash().get("faas:function:" + name + ":" + version, "classes");
        return classes == null ? null : Base64.getDecoder().decode((String) classes);
    }
}
