package com.example.faas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;


import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** The HTTP rules, without workers, so queued jobs stay queued. */
class JobApiTests {

    private static final String ME = "me";

    private static final String JOBS = "/api/v1/jobs";
    private static final String GOOD = "{\"code\":\"x\"}";

    private JobStore store;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        store = TestRedis.store(TestRedis.empty(), 5);
        mvc = MockMvcBuilders
                .standaloneSetup(new JobController(store, TestRedis.limits(5)))
                .defaultRequest(get("/").requestAttr(ApiKeyCheck.OWNER, ME)).setControllerAdvice(new ErrorHandler()).build();
    }

    private static MockHttpServletRequestBuilder submission(String json) {
        return post(JOBS).contentType(MediaType.APPLICATION_JSON).content(json);
    }

    private ResultActions send(String json) throws Exception {
        return mvc.perform(submission(json));
    }

    private String idOf(ResultActions response) throws Exception {
        return response.andReturn().getResponse().getHeader("Location").substring(JOBS.length() + 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "{\"code\":\"\"}", "{\"code\":5}", "{\"code\":\"x\",\"timeoutSeconds\":0}",
            "{\"code\":\"x\",\"timeoutSeconds\":-1}", "{\"code\":\"x\",\"timeoutSeconds\":61}",
            "{\"code\":\"x\",\"timeoutSeconds\":1e15}", "{\"code\":\"x\",\"timeoutSeconds\":\"soon\"}", "not json"})
    void badJobIsRefused(String json) throws Exception {
        send(json).andExpect(status().isBadRequest());
        assertThat(store.recent(ME, 10)).isEmpty();
    }

    @Test
    void codeOverTheSizeLimitIsRefused() throws Exception {
        send("{\"code\":\"" + "é".repeat(501) + "\"}").andExpect(status().isBadRequest());
    }

    @Test
    void submittedJobCanBeLookedUp() throws Exception {
        String id = idOf(send("{\"code\":\"x\",\"timeoutSeconds\":7}").andExpect(status().isAccepted()));
        mvc.perform(get(JOBS + "/" + id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("QUEUED")).andExpect(jsonPath("$.timeoutSeconds").value(7))
                .andExpect(jsonPath("$.code").value("x"));
        mvc.perform(get(JOBS)).andExpect(jsonPath("$[0].id").value(id)).andExpect(jsonPath("$[0].code").doesNotExist());
        mvc.perform(get(JOBS + "/unknown")).andExpect(status().isNotFound());
    }

    @Test
    void fullQueueAnswers429AndKeepsNothing() throws Exception {
        for (int i = 0; i < 5; i++) {
            send(GOOD).andExpect(status().isAccepted());
        }
        send(GOOD).andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
        assertThat(store.recent(ME, 10)).hasSize(5);
    }

    @Test
    void repeatedIdempotencyKeyReturnsTheFirstJob() throws Exception {
        String id = idOf(mvc.perform(submission(GOOD).header("Idempotency-Key", "k1")).andExpect(status().isAccepted()));
        String again = idOf(mvc.perform(submission(GOOD).header("Idempotency-Key", "k1")).andExpect(status().isOk()));
        assertThat(again).isEqualTo(id);
        mvc.perform(submission("{\"code\":\"other\"}").header("Idempotency-Key", "k1"))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(submission(GOOD).header("Idempotency-Key", " ")).andExpect(status().isBadRequest());
    }

    @Test
    void cancelSaysWhatHappened() throws Exception {
        String id = idOf(send(GOOD));
        mvc.perform(post(JOBS + "/" + id + "/cancel")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc.perform(post(JOBS + "/unknown/cancel")).andExpect(status().isNotFound());
        mvc.perform(get(JOBS).param("limit", "0")).andExpect(status().isBadRequest());
    }
}
