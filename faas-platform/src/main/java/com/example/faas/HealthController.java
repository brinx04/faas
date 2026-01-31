package com.example.faas;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.data.redis.connection.RedisConnectionFactory;

// to monitor connectivity with the Redis persistence layer
@RestController
@RequestMapping("/health")
public class HealthController {

    private final RedisConnectionFactory redisConnectionFactory;

    public HealthController(RedisConnectionFactory redisConnectionFactory) {
        this.redisConnectionFactory = redisConnectionFactory;
    }

    @GetMapping
    public String health() {
        return "OK";
    }

    @GetMapping("/redis")
    public String redis() {
        try {
            redisConnectionFactory.getConnection().ping();
            return "REDIS OK";
        } catch (Exception e) {
            return "REDIS DOWN";
        }
    }
}
