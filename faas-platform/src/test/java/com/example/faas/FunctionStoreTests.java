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
        functions.deploy("f", code);
        finish(take(), JobStatus.COMPLETED, CLASSES, null);
    }

    private BuildStatus status(int version) {
        return functions.find("f", version).orElseThrow().status();
    }

    @Test
    void versionIsBuiltOnceThenCallable() {
        functions.deploy("f", "one");
        assertThat(status(1)).isEqualTo(BuildStatus.BUILDING);
        assertThatThrownBy(() -> jobs.call("f", null, "1", 3, null)).isInstanceOf(FunctionNotReadyException.class);

        Claim build = take();
        assertThat(build.kind()).isEqualTo(Job.Kind.BUILD);
        finish(build, JobStatus.COMPLETED, CLASSES, null);
        assertThat(status(1)).isEqualTo(BuildStatus.READY);
        assertThat(functions.classes("f", "1")).isEqualTo("classes".getBytes());

        jobs.call("f", null, "1", 3, null);
        Claim call = take();
        assertThat(call.kind()).isEqualTo(Job.Kind.CALL);
        assertThat(call.content()).isEqualTo("1");
        assertThat(call.version()).isEqualTo("1");
    }

    @Test
    void sameCodeAgainMakesNoNewVersion() {
        assertThat(functions.deploy("f", "one").created()).isTrue();
        assertThat(functions.deploy("f", "one").created()).isFalse();
        assertThat(functions.versions("f")).hasSize(1);
        assertThat(functions.deploy("f", "two").version().version()).isEqualTo(2);
    }

    @Test
    void failedBuildLeavesTheOldVersionActive() {
        deployReady("one");
        functions.deploy("f", "broken");
        finish(take(), JobStatus.COMPILE_ERROR, "", "missing ;");
        assertThat(functions.find("f", 2).orElseThrow().error()).isEqualTo("missing ;");
        jobs.call("f", null, "1", 3, null);
        assertThat(take().version()).isEqualTo("1");
        assertThatThrownBy(() -> jobs.call("f", 2, "1", 3, null)).isInstanceOf(FunctionNotReadyException.class);
    }

    @Test
    void olderBuildThatEndsLastDoesNotReplaceTheNewerVersion() {
        functions.deploy("f", "one");
        functions.deploy("f", "two");
        Claim first = take();
        Claim second = take();
        finish(second, JobStatus.COMPLETED, CLASSES, null);
        finish(first, JobStatus.COMPLETED, CLASSES, null);
        jobs.call("f", null, "1", 3, null);
        assertThat(take().version()).isEqualTo("2");
    }

    @Test
    void cancelledBuildIsMarkedFailed() {
        functions.deploy("f", "one");
        jobs.cancel(jobs.recent(1).getFirst().id());
        assertThat(status(1)).isEqualTo(BuildStatus.FAILED);
        assertThat(functions.deploy("f", "one").created()).as("a failed build can be tried again").isTrue();
    }

    @Test
    void deletedFunctionStaysDeletedAndNumbersAreNotReused() {
        deployReady("one");
        functions.deploy("f", "two");
        Claim building = take();
        assertThat(functions.delete("f")).isTrue();
        finish(building, JobStatus.COMPLETED, CLASSES, null);
        assertThat(functions.versions("f")).isEmpty();
        assertThatThrownBy(() -> jobs.call("f", null, "1", 3, null)).isInstanceOf(FunctionNotReadyException.class);
        assertThat(functions.deploy("f", "one").version().version()).isEqualTo(3);
    }

    @Test
    void numberOfVersionsIsLimited() {
        for (int i = 0; i < 5; i++) {
            functions.deploy("f", "code " + i);
        }
        assertThatThrownBy(() -> functions.deploy("f", "one more")).isInstanceOf(InvalidJobException.class);
        functions.delete("f");
        assertThat(functions.deploy("f", "one more").created()).isTrue();
    }
}
