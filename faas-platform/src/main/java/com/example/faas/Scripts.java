package com.example.faas;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.RedisScript;

/** Loads the Lua scripts, with common.lua in front of each one. */
final class Scripts {

    private Scripts() {
    }

    /** For work already accepted: it also runs when Redis is over its memory limit. */
    static <T> RedisScript<T> always(String name, Class<T> result) {
        return RedisScript.of("#!lua flags=allow-oom\n" + read("common") + read(name), result);
    }

    /** For new work, which Redis itself refuses once it is over its memory limit. */
    static <T> RedisScript<T> unlessFull(String name, Class<T> result) {
        return RedisScript.of(read("common") + read(name), result);
    }

    private static String read(String name) {
        try {
            return new ClassPathResource("redis/" + name + ".lua").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
