package com.example.faas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import com.example.faas.JobStore.Claim;
import com.example.faas.SandboxResult.Timings;

/** The rules for who owns a job, against a real Redis. */
class JobStoreTests {

    private static final String ME = "me";

    private static final Duration LEASE = Duration.ofMillis(300);
    private static final Duration LONG_LEASE = Duration.ofMinutes(1);

    private StringRedisTemplate redis;
    private JobStore store;

    @BeforeEach
    void setUp() {
        redis = TestRedis.empty();
        store = TestRedis.store(redis, 100);
    }

    private String submit() {
        return store.submit(ME, "code", 3, null).jobId();
    }

    private Claim take(String worker, Duration lease) {
        return store.take(worker, lease, 3).orElseThrow();
    }

    private static SandboxResult result(String output) {
        return new SandboxResult(JobStatus.COMPLETED, output, null, 0, new Timings(1L, 2L, 3L, 4L));
    }

    private Job job(String id) {
        return store.find(ME, id).orElseThrow();
    }

    @Test
    void jobIsStoredTakenAndFinished() {
        String id = submit();
        assertThat(job(id).status()).isEqualTo(JobStatus.QUEUED);
        Claim claim = take("a", LEASE);
        assertThat(claim.jobId()).isEqualTo(id);
        assertThat(claim.content()).isEqualTo("code");
        assertThat(job(id).status()).isEqualTo(JobStatus.RUNNING);
        assertThat(store.finish(claim, result("out"))).isTrue();
        Job done = job(id);
        assertThat(done.status()).isEqualTo(JobStatus.COMPLETED);
        assertThat(done.output()).isEqualTo("out");
        assertThat(done.timings()).isEqualTo(new Timings(1L, 2L, 3L, 4L));
        assertThat(redis.opsForStream().size(JobStore.QUEUE)).isZero();
        assertThat(store.take("a", LEASE, 3)).isEmpty();
    }

    @Test
    void eachJobGoesToOneWorkerOnly() throws Exception {
        for (int i = 0; i < 100; i++) {
            submit();
        }
        Set<String> taken = ConcurrentHashMap.newKeySet();
        Set<String> twice = ConcurrentHashMap.newKeySet();
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            for (int w = 0; w < 8; w++) {
                String worker = "w" + w;
                pool.submit(() -> {
                    for (var c = store.take(worker, LONG_LEASE, 3); c.isPresent(); c = store.take(worker, LONG_LEASE, 3)) {
                        if (!taken.add(c.get().jobId())) {
                            twice.add(c.get().jobId());
                        }
                    }
                });
            }
            pool.shutdown();
            assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(taken).hasSize(100);
        assertThat(twice).isEmpty();
    }

    @Test
    void jobOfASilentWorkerGoesToAnotherOneButNotBeforeTheLeaseEnds() throws Exception {
        String id = submit();
        take("dead", LEASE);
        assertThat(store.take("b", LEASE, 3)).isEmpty();
        Thread.sleep(LEASE.toMillis() + 50);
        Claim second = take("b", LEASE);
        assertThat(second.jobId()).isEqualTo(id);
        assertThat(job(id).attempts()).isEqualTo(2);
        assertThat(job(id).workerId()).isEqualTo("b");
    }

    @Test
    void renewingKeepsALongJobWithItsWorker() throws Exception {
        submit();
        Claim claim = take("a", LEASE);
        for (int i = 0; i < 8; i++) {
            Thread.sleep(LEASE.toMillis() / 3);
            assertThat(store.renew(claim)).isTrue();
            assertThat(store.take("b", LEASE, 3)).isEmpty();
        }
    }

    @Test
    void lateWorkerCannotOverwriteTheNewerResult() throws Exception {
        String id = submit();
        Claim slow = take("slow", LEASE);
        Thread.sleep(LEASE.toMillis() + 50);
        Claim current = take("b", LEASE);

        assertThat(store.renew(slow)).isFalse();
        assertThat(store.finish(slow, result("stale"))).isFalse();
        assertThat(job(id).status()).isEqualTo(JobStatus.RUNNING);
        assertThat(store.finish(current, result("fresh"))).isTrue();
        assertThat(store.finish(slow, result("stale"))).isFalse();
        assertThat(store.finish(current, result("again"))).isFalse();
        assertThat(job(id).output()).isEqualTo("fresh");
        assertThat(store.metrics(ME, LEASE).yours().finished()).containsEntry("COMPLETED", 1L);
    }

    @Test
    void leftoverIsFoundBehindManyBusyJobs() throws Exception {
        submit();
        for (int i = 0; i < 40; i++) {
            submit();
        }
        Claim[] claims = new Claim[41];
        for (int i = 0; i < 41; i++) {
            claims[i] = take("a", LONG_LEASE);
        }
        Thread.sleep(LEASE.toMillis() + 50);
        // Everything is renewed except the newest, which is last in the pending list.
        for (int i = 0; i < 40; i++) {
            store.renew(claims[i]);
        }
        assertThat(take("b", LEASE).jobId()).isEqualTo(claims[40].jobId());
    }

    @Test
    void jobThatKeepsLosingItsWorkerIsGivenUpAndListed() throws Exception {
        String id = submit();
        for (int attempt = 1; attempt <= 3; attempt++) {
            take("w" + attempt, LEASE);
            Thread.sleep(LEASE.toMillis() + 50);
        }
        assertThat(store.take("w4", LEASE, 3)).isEmpty();
        assertThat(job(id).status()).isEqualTo(JobStatus.ABANDONED);
        assertThat(job(id).attempts()).isEqualTo(3);
        assertThat(store.abandoned(ME, 10)).extracting(Job::id).containsExactly(id);
        assertThat(redis.opsForStream().size(JobStore.QUEUE)).isZero();
    }

    @Test
    void releasedJobIsAvailableAtOnceAndTheAttemptIsNotCounted() {
        String id = submit();
        assertThat(store.release(take("a", LONG_LEASE))).isTrue();
        assertThat(job(id).status()).isEqualTo(JobStatus.QUEUED);
        assertThat(take("b", LONG_LEASE).jobId()).isEqualTo(id);
        assertThat(job(id).attempts()).isEqualTo(1);
    }

    @Test
    void workerThatGaveAJobBackCanNoLongerChangeIt() {
        String id = submit();
        Claim old = take("a", LONG_LEASE);
        store.release(old);
        Claim current = take("b", LONG_LEASE);
        assertThat(store.finish(old, result("late"))).isFalse();
        assertThat(store.renew(old)).isFalse();
        assertThat(store.release(old)).isFalse();
        assertThat(store.finish(current, result("right"))).isTrue();
        assertThat(job(id).output()).isEqualTo("right");
    }

    @Test
    void cancellingWorksBeforeAndDuringARun() {
        String waiting = submit();
        assertThat(store.cancel(ME, waiting)).contains(JobStatus.CANCELLED);
        assertThat(store.take("a", LEASE, 3)).isEmpty();

        String running = submit();
        Claim claim = take("a", LEASE);
        assertThat(store.cancel(ME, running)).contains(JobStatus.CANCELLED);
        assertThat(store.renew(claim)).isFalse();
        assertThat(store.finish(claim, result("too late"))).isFalse();
        assertThat(job(running).status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(store.cancel(ME, "nothing")).isEmpty();
    }

    @Test
    void cancellingAFinishedJobChangesNothing() {
        String id = submit();
        store.finish(take("a", LEASE), result("out"));
        assertThat(store.cancel(ME, id)).contains(JobStatus.COMPLETED);
        assertThat(job(id).status()).isEqualTo(JobStatus.COMPLETED);
    }

    @Test
    void fullQueueRefusesUntilAJobEnds() {
        JobStore small = TestRedis.store(redis, 2);
        small.submit(ME, "x", 3, null);
        small.submit(ME, "x", 3, null);
        assertThatThrownBy(() -> small.submit(ME, "x", 3, null)).isInstanceOf(OverloadedException.class);
        assertThat(small.recent(ME, 10)).hasSize(2);
        Claim claim = take("a", LEASE);
        assertThatThrownBy(() -> small.submit(ME, "x", 3, null)).isInstanceOf(OverloadedException.class);
        small.finish(claim, result(""));
        small.submit(ME, "x", 3, null);
    }

    @Test
    void sameIdempotencyKeyMakesOneJobEvenWhenSentTogether() throws Exception {
        Set<String> ids = ConcurrentHashMap.newKeySet();
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 30; i++) {
                pool.submit(() -> ids.add(store.submit(ME, "code", 3, "key").jobId()));
            }
        }
        assertThat(ids).hasSize(1);
        assertThat(store.recent(ME, 100)).hasSize(1);
        assertThatThrownBy(() -> store.submit(ME, "other code", 3, "key")).isInstanceOf(IdempotencyMismatchException.class);
    }

    @Test
    void listsAreNewestFirstWithoutCodeAndSkipExpiredJobs() throws Exception {
        String first = submit();
        Thread.sleep(5);
        String second = submit();
        Thread.sleep(5);
        String expired = submit();
        redis.delete("faas:job:" + expired);
        List<Job> jobs = store.recent(ME, 10);
        assertThat(jobs).extracting(Job::id).containsExactly(second, first);
        assertThat(jobs).allSatisfy(j -> assertThat(j.code()).isNull());
    }

    @Test
    void onlyRecentWorkersCountAsAlive() throws Exception {
        store.reportWorker("old", 4, 0);
        Thread.sleep(LEASE.toMillis() + 50);
        store.reportWorker("new", 4, 1);
        assertThat(store.workersSeenWithin(LEASE)).containsExactly("new");
        store.reportWorker("new", 4, null);
        assertThat(store.workersSeenWithin(LEASE)).isEmpty();
    }
}
