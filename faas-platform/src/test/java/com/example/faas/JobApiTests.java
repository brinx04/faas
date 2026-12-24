package com.example.faas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** The HTTP rules, without workers, so queued jobs stay queued. */
class JobApiTests {

    private final JobService service = newService(5);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new JobController(service)).build();

    private static JobService newService(int queueCapacity) {
        return new JobService(new JobLimits(queueCapacity, 1_000, 60, 50));
    }

    private ResultActions send(String path, String json) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "{\"code\":\"\"}", "{\"code\":5}", "{\"code\":\"x\",\"timeout\":0}", "{\"code\":\"x\",\"timeout\":-1}",
            "{\"code\":\"x\",\"timeout\":61}", "{\"code\":\"x\",\"timeout\":1e15}", "{\"code\":\"x\",\"timeout\":\"soon\"}"})
    void badJobIsRefused(String json) throws Exception {
        send("/run", json).andExpect(status().isBadRequest());
        assertThat(service.getAllJobs()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"code\":\"x\"}", "{\"code\":\"x\",\"count\":-5}", "{\"code\":\"x\",\"count\":0}",
            "{\"code\":\"x\",\"count\":51}", "{\"code\":\"x\",\"count\":1e15}"})
    void badBatchIsRefused(String json) throws Exception {
        send("/run/batch", json).andExpect(status().isBadRequest());
        assertThat(service.getAllJobs()).isEmpty();
    }

    @Test
    void codeOverTheSizeLimitIsRefused() throws Exception {
        send("/run", "{\"code\":\"" + "é".repeat(501) + "\"}").andExpect(status().isBadRequest());
    }

    @Test
    void fullQueueAnswers429AndKeepsNothing() throws Exception {
        for (int i = 0; i < 5; i++) {
            send("/run", "{\"code\":\"x\"}").andExpect(status().isOk());
        }
        send("/run", "{\"code\":\"x\"}").andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
        mvc.perform(get("/jobs")).andExpect(jsonPath("$.length()").value(5));
    }

    @Test
    void batchIsAcceptedWholeOrNotAtAll() throws Exception {
        send("/run/batch", "{\"code\":\"x\",\"count\":3}").andExpect(status().isOk());
        send("/run/batch", "{\"code\":\"x\",\"count\":3}").andExpect(status().isTooManyRequests());
        assertThat(service.getAllJobs()).hasSize(3);
    }

    @Test
    void noJobIsLostWhenManyThreadsUseTheListAtOnce() throws Exception {
        JobService busy = newService(100_000);
        Set<String> accepted = ConcurrentHashMap.newKeySet();
        Set<Exception> errors = ConcurrentHashMap.newKeySet();
        try (ExecutorService pool = Executors.newFixedThreadPool(16)) {
            for (int t = 0; t < 16; t++) {
                boolean reader = t % 4 == 0;
                pool.submit(() -> {
                    try {
                        for (int i = 0; i < (reader ? 200 : 4_000); i++) {
                            if (reader) {
                                busy.getAllJobs();
                            } else {
                                accepted.add(busy.submitJob("x", 1).getId());
                            }
                        }
                    } catch (Exception e) {
                        errors.add(e);
                    }
                });
            }
            pool.shutdown();
            assertThat(pool.awaitTermination(60, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(errors).isEmpty();
        assertThat(busy.getAllJobs()).doesNotContainNull();
        assertThat(busy.getAllJobs().stream().filter(Objects::nonNull).map(Job::getId).collect(Collectors.toSet()))
                .isEqualTo(accepted);
    }
}
