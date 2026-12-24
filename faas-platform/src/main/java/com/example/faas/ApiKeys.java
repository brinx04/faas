package com.example.faas;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** Keys that callers send, each belonging to a named owner. Redis holds only their hashes. */
@Component
public class ApiKeys {

    private static final String KEYS = "faas:keys";

    private final StringRedisTemplate redis;

    public ApiKeys(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** @return the new key, which cannot be read back later */
    public String add(String owner) {
        if (!owner.matches("[a-z][a-z0-9-]{0,62}")) {
            throw new IllegalArgumentException("A name is 1 to 63 lower-case letters, digits or dashes, starting with a letter");
        }
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        String key = "faas_" + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        // A fast hash is enough, because the key is random and far too long to guess.
        redis.opsForHash().put(KEYS, JobStore.sha256(key), owner);
        return key;
    }

    public Optional<String> ownerOf(String key) {
        return Optional.ofNullable(redis.<String, String>opsForHash().get(KEYS, JobStore.sha256(key)));
    }

    /** Removes every key of this owner. Its jobs and functions stay. */
    public int revoke(String owner) {
        int revoked = 0;
        for (Map.Entry<String, String> key : redis.<String, String>opsForHash().entries(KEYS).entrySet()) {
            if (key.getValue().equals(owner)) {
                revoked += redis.opsForHash().delete(KEYS, key.getKey()).intValue();
            }
        }
        return revoked;
    }
}
