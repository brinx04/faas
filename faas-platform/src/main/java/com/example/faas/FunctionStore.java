package com.example.faas;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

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
    private static final RedisScript<List> DEPLOY = Scripts.unlessFull("deploy", List.class);
    private static final RedisScript<Long> DELETE = Scripts.always("delete", Long.class);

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

    public Deployment deploy(String owner, String name, String code) {
        List<String> args = new ArrayList<>(List.of(owner, name, code, JobStore.sha256(code), UUID.randomUUID().toString(),
                String.valueOf(limits.versionsPerKey()), String.valueOf(BUILD_TIMEOUT_SECONDS)));
        args.addAll(limits.forAdding());
        List<?> reply = redis.execute(DEPLOY, List.of(), args.toArray());
        switch ((String) reply.getFirst()) {
            case "LIMIT" -> throw new InvalidJobException(
                    "The limit of " + limits.versionsPerKey() + " function versions is reached. Delete a function first.");
            case "ACCEPTED", "EXISTING" -> {
                int version = Integer.parseInt((String) reply.get(1));
                return new Deployment(find(owner, name, version).orElseThrow(), "ACCEPTED".equals(reply.getFirst()));
            }
            default -> throw JobStore.refused((String) reply.getFirst());
        }
    }

    public Optional<Version> find(String owner, String name, int version) {
        List<Object> f = redis.opsForHash().multiGet(key(owner, name) + ":" + version,
                List.of("status", "error", "createdAt"));
        return f.getFirst() == null ? Optional.empty()
                : Optional.of(new Version(name, version, BuildStatus.valueOf((String) f.get(0)), (String) f.get(1),
                        Instant.ofEpochMilli(Long.parseLong((String) f.get(2)))));
    }

    /** Oldest first. */
    public List<Version> versions(String owner, String name) {
        Object latest = redis.opsForHash().get(key(owner, name), "latest");
        List<Version> versions = new ArrayList<>();
        for (int v = 1; latest != null && v <= Integer.parseInt((String) latest); v++) {
            find(owner, name, v).ifPresent(versions::add);
        }
        return versions;
    }

    /** Names with the version that is called by default, which is missing until a build succeeds. */
    public List<Map<String, Object>> list(String owner) {
        List<Map<String, Object>> functions = new ArrayList<>();
        for (String name : redis.opsForZSet().reverseRange("faas:functions:" + owner, 0, -1)) {
            Object active = redis.opsForHash().get(key(owner, name), "active");
            functions.add(active == null ? Map.of("name", name)
                    : Map.of("name", name, "activeVersion", Integer.valueOf((String) active)));
        }
        return functions;
    }

    public boolean delete(String owner, String name) {
        return redis.execute(DELETE, List.of(), owner, name) == 1;
    }

    /** The built classes, or null if there is no such version. */
    byte[] classes(String owner, String name, String version) {
        Object classes = redis.opsForHash().get(key(owner, name) + ":" + version, "classes");
        return classes == null ? null : Base64.getDecoder().decode((String) classes);
    }

    /** Neither name can contain a slash or a colon, so two owners can never share a key. */
    private static String key(String owner, String name) {
        return "faas:function:" + owner + "/" + name;
    }
}
