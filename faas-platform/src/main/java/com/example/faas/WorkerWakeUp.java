package com.example.faas;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/** Lets a new job start at once instead of at the next look. Missing a message is harmless. */
@Configuration
@ConditionalOnBooleanProperty(name = "faas.worker.enabled", matchIfMissing = true)
class WorkerWakeUp {

    @Bean
    RedisMessageListenerContainer wakeUps(RedisConnectionFactory redis, Worker worker) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(redis);
        container.addMessageListener(worker, new ChannelTopic(JobStore.WAKE_CHANNEL));
        return container;
    }
}
