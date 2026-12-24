package com.example.faas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Base64;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import com.example.faas.FunctionStore.BuildStatus;
import com.example.faas.JobStore.Claim;
import com.example.faas.SandboxResult.Timings;

/** The rules for versions, against a real Redis and without sandboxes. */
class FunctionStoreTests {

    private static final String ME = "me";

    private static final Duration LEASE = Duration.ofMinutes(1);
    private static final String CLASSES = Base64.getEncoder().encodeToString("classes".getBytes());

    private JobStore jobs;
    private FunctionStore functions;

    @BeforeEach
    void setUp() {
        StringRedisTemplate redis = TestRedis.empty();
        jobs = TestRedis.store(redis, 100);
        functions = new FunctionStore(redis, TestRedis.limits(100));
    }

    private Claim take() {
        return jobs.take("w", LEASE, 3).orElseThrow();
    }

    private void finish(Claim claim, JobStatus status, String output, String error) {
        assertThat(jobs.finish(claim, new SandboxResult(status, output, error, 0, new Timings(1L, 1L, 1L, 1L)))).isTrue();
    }

    private void deployReady(String code) {
        functions.deploy(ME, "f", code);
        finish(take(), JobStatus.COMPLETED, CLASSES, null);
    }

    private BuildStatus status(int version) {
        return functions.find(ME, "f", version).orElseThrow().status();
    }

    @Test
    void versionIsBuiltOnceThenCallable() {
        functions.deploy(ME, "f", "one");
        assertThat(status(1)).isEqualTo(BuildStatus.BUILDING);
        assertThatThrownBy(() -> jobs.call(ME, "f", null, "1", 3, null)).isInstanceOf(FunctionNotReadyException.class);

        Claim build = take();
        assertThat(build.kind()).isEqualTo(Job.Kind.BUILD);
        finish(build, JobStatus.COMPLETED, CLASSES, null);
        assertThat(status(1)).isEqualTo(BuildStatus.READY);
        assertThat(functions.classes(ME, "f", "1")).isEqualTo("classes".getBytes());

        jobs.call(ME, "f", null, "1", 3, null);
        Claim call = take();
        assertThat(call.kind()).isEqualTo(Job.Kind.CALL);
        assertThat(call.content()).isEqualTo("1");
        assertThat(call.version()).isEqualTo("1");
    }

    @Test
    void sameCodeAgainMakesNoNewVersion() {
        assertThat(functions.deploy(ME, "f", "one").created()).isTrue();
        assertThat(functions.deploy(ME, "f", "one").created()).isFalse();
        assertThat(functions.versions(ME, "f")).hasSize(1);
        assertThat(functions.deploy(ME, "f", "two").version().version()).isEqualTo(2);
    }

    @Test
    void failedBuildLeavesTheOldVersionActive() {
        deployReady("one");
        functions.deploy(ME, "f", "broken");
        finish(take(), JobStatus.COMPILE_ERROR, "", "missing ;");
        assertThat(functions.find(ME, "f", 2).orElseThrow().error()).isEqualTo("missing ;");
        jobs.call(ME, "f", null, "1", 3, null);
        assertThat(take().version()).isEqualTo("1");
        assertThatThrownBy(() -> jobs.call(ME, "f", 2, "1", 3, null)).isInstanceOf(FunctionNotReadyException.class);
    }

    @Test
    void olderBuildThatEndsLastDoesNotReplaceTheNewerVersion() {
        functions.deploy(ME, "f", "one");
        functions.deploy(ME, "f", "two");
        Claim first = take();
        Claim second = take();
        finish(second, JobStatus.COMPLETED, CLASSES, null);
        finish(first, JobStatus.COMPLETED, CLASSES, null);
        jobs.call(ME, "f", null, "1", 3, null);
        assertThat(take().version()).isEqualTo("2");
    }

    @Test
    void cancelledBuildIsMarkedFailed() {
        functions.deploy(ME, "f", "one");
        jobs.cancel(ME, jobs.recent(ME, 1).getFirst().id());
        assertThat(status(1)).isEqualTo(BuildStatus.FAILED);
        assertThat(functions.deploy(ME, "f", "one").created()).as("a failed build can be tried again").isTrue();
    }

    @Test
    void deletedFunctionStaysDeletedAndNumbersAreNotReused() {
        deployReady("one");
        functions.deploy(ME, "f", "two");
        Claim building = take();
        assertThat(functions.delete(ME, "f")).isTrue();
        finish(building, JobStatus.COMPLETED, CLASSES, null);
        assertThat(functions.versions(ME, "f")).isEmpty();
        assertThatThrownBy(() -> jobs.call(ME, "f", null, "1", 3, null)).isInstanceOf(FunctionNotReadyException.class);
        assertThat(functions.deploy(ME, "f", "one").version().version()).isEqualTo(3);
    }

    @Test
    void numberOfVersionsIsLimited() {
        for (int i = 0; i < 5; i++) {
            functions.deploy(ME, "f", "code " + i);
        }
        assertThatThrownBy(() -> functions.deploy(ME, "f", "one more")).isInstanceOf(InvalidJobException.class);
        functions.delete(ME, "f");
        assertThat(functions.deploy(ME, "f", "one more").created()).isTrue();
    }
}
