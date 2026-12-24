package com.example.faas;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.example.faas.JobStore.Claim;
import com.example.faas.SandboxResult.Timings;

/** The running application forgets old jobs by itself, even if nobody lists them. */
@SpringBootTest(properties = {"faas.jobs.keep-finished=1s", "faas.worker.enabled=false"})
class TrimmingTests {

    private static final String ME = "me";

    @DynamicPropertySource
    static void redis(DynamicPropertyRegistry registry) {
        TestRedis.configureSmall(registry);
    }

    @Autowired
    JobStore store;

    @Autowired
    StringRedisTemplate redis;

    @Test
    void idsOfOldJobsLeaveEveryIndex() throws Exception {
        store.createGroup();
        for (int i = 0; i < 20; i++) {
            store.submit(ME, "code", 3, "key-" + i);
            Claim claim = store.take("w", Duration.ofMinutes(1), 3).orElseThrow();
            store.finish(claim, new SandboxResult(JobStatus.COMPLETED, "", null, 0, new Timings(1L, 1L, 1L, 1L)));
        }
        store.submit(ME, "code", 3, null);
        store.take("w", Duration.ofMinutes(1), 1);
        Thread.sleep(5);
        assertThat(store.take("w", Duration.ofMillis(1), 1)).isEmpty();
        String waiting = store.submit(ME, "code", 3, null).jobId();

        for (int i = 0; i < 200 && redis.opsForZSet().size("faas:jobs:" + ME) > 1; i++) {
            Thread.sleep(100);
        }
        assertThat(redis.opsForZSet().range("faas:jobs:" + ME, 0, -1)).as("only the waiting job is left").containsExactly(waiting);
        assertThat(redis.opsForZSet().size("faas:abandoned:" + ME)).isZero();
        assertThat(redis.keys("faas:idem:*")).isEmpty();
        assertThat(redis.keys("faas:job:*")).containsExactly("faas:job:" + waiting);
    }
}
