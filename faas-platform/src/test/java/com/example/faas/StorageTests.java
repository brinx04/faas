package com.example.faas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.example.faas.JobStore.Claim;
import com.example.faas.JobStore.Storage;
import com.example.faas.SandboxResult.Timings;

/** What happens as Redis fills up, against a real Redis with 20 MB. */
class StorageTests {

    private static final String ME = "me";

    private static final Duration LEASE = Duration.ofMinutes(1);
    private static final String LONG = "x".repeat(65_536);

    private StringRedisTemplate redis;
    private JobStore store;

    @BeforeEach
    void setUp() {
        redis = TestRedis.emptySmall();
        store = TestRedis.store(redis, 100);
    }

    @AfterEach
    void emptyAgain() {
        TestRedis.emptySmall();
    }

    private Claim take() {
        return store.take("w", LEASE, 3).orElseThrow();
    }

    private static SandboxResult longResult() {
        return new SandboxResult(JobStatus.RUNTIME_ERROR, LONG, LONG, 1, new Timings(1L, 1L, 1L, 1L));
    }

    /** Fills Redis from outside, past what this service would allow itself. */
    private void fill() {
        try {
            for (int i = 0; i < 1_000; i++) {
                redis.opsForValue().set("filler:" + i, LONG);
            }
        } catch (DataAccessException e) {
            return;
        }
        throw new AssertionError("Redis did not fill up");
    }

    @Test
    void finishedResultsNeverFillTheStore() {
        // 78 MB of results in all, almost four times what fits.
        for (int i = 0; i < 600; i++) {
            store.submit(ME, "code", 3, null);
            assertThat(store.finish(take(), longResult())).isTrue();
        }
        assertThat(store.recent(ME, 1)).hasSize(1);
        Storage storage = store.storage();
        assertThat(storage.finishedBytes()).isBetween(1L, storage.maxBytes() * 40 / 100);
        assertThat(storage.acceptingWork()).isTrue();
    }

    @Test
    void newWorkIsRefusedBeforeRedisIsFullAndAcceptedAgainLater() {
        String waiting = store.submit(ME, "code", 3, "key").jobId();
        int stored = 0;
        while (store.storage().acceptingWork()) {
            redis.opsForValue().set("filler:" + stored++, LONG);
        }
        // Clearly past the line, because Redis's own use of memory moves a little.
        redis.opsForValue().set("filler:" + stored++, LONG);
        redis.opsForValue().set("filler:" + stored++, LONG);
        assertThat(store.storage().usedBytes()).as("room is left").isLessThan(store.storage().maxBytes() * 80 / 100);
        assertThatThrownBy(() -> store.submit(ME, "code", 3, null)).isInstanceOf(OverloadedException.class);
        assertThatThrownBy(() -> new FunctionStore(redis, TestRedis.limits(100)).deploy(ME, "f", "code"))
                .isInstanceOf(OverloadedException.class);
        assertThat(store.submit(ME, "code", 3, "key").jobId()).as("a repeated request still gets its answer").isEqualTo(waiting);
        assertThat(store.finish(take(), longResult())).isTrue();
        redis.delete(List.of("filler:0", "filler:1", "filler:2", "filler:3", "filler:4", "filler:5",
                "filler:6", "filler:7"));
        assertThat(store.submit(ME, "code", 3, null).created()).isTrue();
    }

    @Test
    void healthAndMetricsShowThatStorageIsFull() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new StatusController(store,
                new WorkerProperties(false, 4, LEASE, LEASE, 3)))
                .defaultRequest(get("/").requestAttr(ApiKeyCheck.OWNER, ME)).build();
        mvc.perform(get("/api/v1/health")).andExpect(jsonPath("$.status").value("UP"));
        fill();
        mvc.perform(get("/api/v1/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("STORAGE_FULL"));
        mvc.perform(get("/api/v1/metrics")).andExpect(jsonPath("$.storage.acceptingWork").value(false))
                .andExpect(jsonPath("$.storage.maxBytes").value(20 * 1024 * 1024));
    }

    @Test
    void sizeOfFinishedJobsIsCountedExactly() {
        String cancelled = store.submit(ME, "code", 3, null).jobId();
        store.cancel(ME, cancelled);
        store.submit(ME, "code", 3, null);
        store.finish(take(), longResult());
        assertThat(store.storage().finishedBytes()).isGreaterThan(2 * LONG.length());
        new JobStore(redis, new JobLimits(100, 100, 100, 5, 1_000, 1_000, 60, Duration.ZERO, 40, 40, 75)).trim();
        assertThat(store.storage().finishedBytes()).isZero();
        assertThat(redis.keys("faas:job:*")).isEmpty();
    }

    @Test
    void runningJobsKeepTheirLeaseAndSaveTheirResultsWhenRedisIsFull() {
        for (int i = 0; i < 4; i++) {
            store.submit(ME, "code", 3, null);
        }
        Claim[] claims = {take(), take(), take(), take()};
        fill();
        store.reportWorker("w", 4, 4);
        for (Claim claim : claims) {
            assertThat(store.renew(claim)).isTrue();
            assertThat(store.finish(claim, longResult())).isTrue();
            assertThat(store.find(ME, claim.jobId()).orElseThrow().output()).isEqualTo(LONG);
        }
    }
}
