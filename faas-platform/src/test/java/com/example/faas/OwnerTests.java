package com.example.faas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.data.redis.core.StringRedisTemplate;

import com.example.faas.JobStore.Claim;
import com.example.faas.SandboxResult.Timings;

/** Owners of different API keys cannot see, change or crowd out each other's work. */
class OwnerTests {

    private static final Duration LEASE = Duration.ofMinutes(1);
    private static final String A = "alice";
    private static final String B = "bob";

    private StringRedisTemplate redis;
    private JobStore store;

    @BeforeEach
    void setUp() {
        redis = TestRedis.empty();
        store = TestRedis.store(redis, new JobLimits(20, 8, 2, 3, 1_000, 1_000, 60, Duration.ofHours(1), 40, 40, 75));
    }

    private String submit(String owner) {
        return store.submit(owner, "code", 3, null).jobId();
    }

    private Claim take() {
        return store.take("w", LEASE, 3).orElseThrow();
    }

    private void finish(Claim claim, String output) {
        assertThat(store.finish(claim, new SandboxResult(JobStatus.COMPLETED, output, null, 0, new Timings(1L, 1L, 1L, 1L)))).isTrue();
    }

    @Test
    void jobsOfOthersLookAsIfTheyDidNotExist() {
        String id = store.submit(A, "code", 3, "key").jobId();
        assertThat(store.find(B, id)).isEmpty();
        assertThat(store.cancel(B, id)).isEmpty();
        assertThat(store.recent(B, 10)).isEmpty();
        assertThat(store.metrics(B, LEASE).yours().active()).isZero();
        assertThat(store.submit(B, "other", 3, "key").jobId()).as("idempotency keys are separate too").isNotEqualTo(id);
        assertThat(store.find(A, id).orElseThrow().status()).isEqualTo(JobStatus.QUEUED);
    }

    @Test
    void functionsOfOthersCannotBeSeenCalledOrDeleted() {
        FunctionStore functions = new FunctionStore(redis, TestRedis.limits(100));
        functions.deploy(A, "f", "code");
        finish(take(), "Y2xhc3Nlcw==");
        assertThat(functions.list(B)).isEmpty();
        assertThat(functions.versions(B, "f")).isEmpty();
        assertThat(functions.delete(B, "f")).isFalse();
        assertThatThrownBy(() -> store.call(B, "f", null, "1", 3, null)).isInstanceOf(FunctionNotReadyException.class);
        functions.deploy(B, "f", "other code");
        assertThat(functions.classes(A, "f", "1")).isEqualTo("classes".getBytes());
        assertThat(functions.classes(B, "f", "1")).isNull();
        store.call(A, "f", null, "1", 3, null);
    }

    @Test
    void oneOwnerCannotUseUpTheQueueOfAnother() {
        for (int i = 0; i < 8; i++) {
            submit(A);
        }
        assertThatThrownBy(() -> submit(A)).isInstanceOf(OverloadedException.class);
        submit(B);
    }

    @Test
    void jobsOfOneOwnerDoNotHoldUpAnother() {
        List<String> first = List.of(submit(A), submit(A), submit(A), submit(A));
        String other = submit(B);
        Claim one = take();
        Claim two = take();
        assertThat(List.of(one.jobId(), two.jobId())).containsExactlyElementsOf(first.subList(0, 2));
        assertThat(take().jobId()).as("third to run, though fifth to arrive").isEqualTo(other);
        assertThat(store.take("w", LEASE, 3)).as("alice already has two").isEmpty();
        finish(one, "");
        assertThat(take().jobId()).isEqualTo(first.get(2));
        finish(two, "");
        assertThat(take().jobId()).isEqualTo(first.get(3));
    }

    @Test
    void withTheDefaultsOneOwnerCannotHoldEverySlot() {
        Binder nothingSet = new Binder(new MapConfigurationPropertySource());
        int slots = nothingSet.bindOrCreate("faas.worker", WorkerProperties.class).slots();
        store = TestRedis.store(redis, nothingSet.bindOrCreate("faas.jobs", JobLimits.class));
        for (int i = 0; i < 3 * slots; i++) {
            submit(A);
        }
        for (int i = 0; i < slots - 1; i++) {
            take();
        }
        assertThat(store.take("w", LEASE, 3)).as("the last slot stays free").isEmpty();
        String other = submit(B);
        assertThat(take().jobId()).as("starts at once").isEqualTo(other);
    }

    @Test
    void cancellingAWaitingJobKeepsTheRestInOrder() {
        List<String> ids = List.of(submit(A), submit(A), submit(A), submit(A));
        store.cancel(A, ids.get(2)); // in alice's own line
        store.cancel(A, ids.get(0)); // in the shared queue, so the next one moves up
        assertThat(take().jobId()).isEqualTo(ids.get(1));
        assertThat(take().jobId()).isEqualTo(ids.get(3));
        assertThat(store.take("w", LEASE, 3)).isEmpty();
        assertThat(store.metrics(A, LEASE).yours().active()).isEqualTo(2);
    }

    @Test
    void resultsOfOneOwnerDoNotPushOutThoseOfAnother() {
        StringRedisTemplate small = TestRedis.emptySmall();
        store = TestRedis.store(small, new JobLimits(20, 8, 2, 3, 1_000, 1_000, 60, Duration.ofHours(1), 40, 10, 75));
        String kept = submit(B);
        finish(take(), "result");
        for (int i = 0; i < 60; i++) {
            submit(A);
            finish(take(), "x".repeat(65_536));
        }
        assertThat(store.find(B, kept).orElseThrow().output()).isEqualTo("result");
        assertThat(store.storage().finishedBytes()).isLessThan(store.storage().maxBytes() * 11 / 100);
        TestRedis.emptySmall();
    }

    @Test
    void keysWorkUntilTheyAreRevoked() {
        ApiKeys keys = new ApiKeys(redis);
        String key = keys.add(A);
        String second = keys.add(A);
        assertThat(keys.ownerOf(key)).contains(A);
        assertThat(keys.ownerOf(key + "x")).isEmpty();
        assertThat(redis.opsForHash().entries("faas:keys").toString()).doesNotContain(key);
        assertThat(keys.revoke(B)).isZero();
        assertThat(keys.revoke(A)).isEqualTo(2);
        assertThat(keys.ownerOf(second)).isEmpty();
        assertThatThrownBy(() -> keys.add("a:b")).isInstanceOf(IllegalArgumentException.class);
    }
}
