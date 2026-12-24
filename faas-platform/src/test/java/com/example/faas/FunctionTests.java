package com.example.faas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import tools.jackson.databind.JsonNode;

/** Deploys and calls functions over HTTP, in real sandboxes. */
@SpringBootTest
class FunctionTests {

    private static final String FUNCTIONS = "/api/v1/functions";

    @DynamicPropertySource
    static void redis(DynamicPropertyRegistry registry) {
        TestRedis.configure(registry);
    }

    @BeforeAll
    static void buildSandbox() throws Exception {
        SandboxContainers.buildImage();
    }

    @Autowired
    WebApplicationContext context;

    @Autowired
    ApiKeys keys;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .defaultRequest(get("/").header("Authorization", "Bearer " + keys.add("me"))).build();
    }

    private static String handler(String body) {
        return "public class Main { static int calls = 0; public static String handle(String input) throws Exception { "
                + body + " } }";
    }

    private MockHttpServletResponse send(String path, String json) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json)).andReturn().getResponse();
    }

    /** Returns the version once its build has ended. */
    private JsonNode deploy(String name, String code) throws Exception {
        String json = "{\"name\":\"" + name + "\",\"code\":\"" + code.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
        MockHttpServletResponse response = send(FUNCTIONS, json);
        assertThat(response.getStatus()).isEqualTo(202);
        for (int i = 0; i < 600; i++) {
            JsonNode version = Json.parse(
                    mvc.perform(get(response.getHeader("Location"))).andReturn().getResponse().getContentAsString());
            if (!"BUILDING".equals(version.get("status").asString())) {
                return version;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("the build did not end");
    }

    private JsonNode call(String name, String input) throws Exception {
        MockHttpServletResponse response = send(FUNCTIONS + "/" + name + "/invoke?timeoutSeconds=5", input);
        assertThat(response.getStatus()).isEqualTo(200);
        return Json.parse(response.getContentAsString());
    }

    @Test
    void functionTakesAndReturnsJson() throws Exception {
        assertThat(deploy("echo", handler("System.out.println(\"a log line\"); return \"{\\\"got\\\":\" + input + \"}\";"))
                .get("status").asString()).isEqualTo("READY");
        JsonNode answer = call("echo", "{\"a\":[1,\"\u00e9\"]}");
        assertThat(answer.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(answer.get("result")).isEqualTo(Json.parse("{\"got\":{\"a\":[1,\"\u00e9\"]}}"));
        assertThat(answer.get("logs").asString()).contains("a log line");
    }

    @Test
    void callsDoNotShareMemoryOrOutput() throws Exception {
        deploy("counter", handler("calls++; return \"[\" + calls + \",\" + input + \"]\";"));
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            List<Future<JsonNode>> answers = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                String input = String.valueOf(i);
                answers.add(pool.submit(() -> call("counter", input)));
            }
            for (int i = 0; i < 12; i++) {
                assertThat(answers.get(i).get().get("result")).isEqualTo(Json.parse("[1," + i + "]"));
            }
        }
    }

    @Test
    void buildNeverRunsTheCode() throws Exception {
        JsonNode version = deploy("static-loop", "public class Main { static boolean on = true; static { while (on) {} } "
                + "public static String handle(String input) { return input; } }");
        assertThat(version.get("status").asString()).isEqualTo("READY");
        assertThat(call("static-loop", "1").get("status").asString()).isEqualTo("TIMEOUT");
    }

    @Test
    void brokenCodeFailsToBuild() throws Exception {
        JsonNode version = deploy("broken", handler("return 5;"));
        assertThat(version.get("status").asString()).isEqualTo("FAILED");
        assertThat(version.get("error").asString()).contains("incompatible types");
        assertThat(deploy("no-handler", "public class Main {}").get("error").asString()).contains("handle(String input)");
        assertThat(send(FUNCTIONS + "/broken/invoke", "1").getStatus()).isEqualTo(404);
    }

    @Test
    void failuresAreReported() throws Exception {
        deploy("moody", handler("if (input.equals(\"1\")) throw new IllegalStateException(\"no\"); "
                + "if (input.equals(\"2\")) return \"not json\"; "
                + "if (input.equals(\"3\")) System.exit(0); "
                + "if (input.equals(\"4\")) new Thread(() -> { while (true) {} }).start(); return input;"));
        JsonNode thrown = call("moody", "1");
        assertThat(thrown.get("status").asString()).isEqualTo("RUNTIME_ERROR");
        assertThat(thrown.get("error").asString()).contains("IllegalStateException: no");
        assertThat(call("moody", "2").get("error").asString()).isEqualTo("The function must return JSON");
        assertThat(call("moody", "3").get("status").asString()).as("exit without a result").isEqualTo("RUNTIME_ERROR");
        assertThat(call("moody", "4").get("status").asString()).as("thread left running").isEqualTo("COMPLETED");
    }

    @Test
    void badRequestsAreRefused() throws Exception {
        assertThat(send(FUNCTIONS, "{\"name\":\"../x\",\"code\":\"x\"}").getStatus()).isEqualTo(400);
        assertThat(send(FUNCTIONS, "{\"name\":\"x\"}").getStatus()).isEqualTo(400);
        assertThat(send(FUNCTIONS + "/nothing/invoke", "1").getStatus()).isEqualTo(404);
        assertThat(send(FUNCTIONS + "/nothing/invoke", "{oops").getStatus()).isEqualTo(400);
        assertThat(send(FUNCTIONS + "/nothing/invoke?timeoutSeconds=0", "1").getStatus()).isEqualTo(400);
    }

    @Test
    void everythingButHealthNeedsAKey() throws Exception {
        MockMvc anonymous = MockMvcBuilders.webAppContextSetup(context).build();
        for (String path : List.of("/jobs", "/jobs/x", "/jobs/abandoned", "/functions", "/functions/x/versions", "/metrics")) {
            assertThat(anonymous.perform(get("/api/v1" + path)).andReturn().getResponse().getStatus()).as(path).isEqualTo(401);
            assertThat(anonymous.perform(get("/api/v1" + path).header("Authorization", "Bearer faas_wrong")).andReturn()
                    .getResponse().getStatus()).as(path).isEqualTo(401);
        }
        assertThat(anonymous.perform(post("/api/v1/jobs").contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"x\"}"))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(anonymous.perform(get("/api/v1/health")).andReturn().getResponse().getStatus()).isEqualTo(200);
    }
}
