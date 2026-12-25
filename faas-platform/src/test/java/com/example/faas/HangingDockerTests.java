package com.example.faas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import tools.jackson.databind.JsonNode;

/** Calls a function while the docker command hangs once. */
@SpringBootTest
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "the docker command used here is a shell script")
class HangingDockerTests {

    private static final String GROUP = "faas-hang-test";

    @TempDir
    static Path dir;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) throws Exception {
        // Passes everything on to the real command, except that one step hangs if a file with its name exists.
        Path docker = dir.resolve("docker");
        Files.writeString(docker, """
                #!/bin/sh
                if mv "%1$s/$1" "%1$s/$1.hung" 2>/dev/null; then exec sleep 120; fi
                exec docker "$@"
                """.formatted(dir));
        assertThat(docker.toFile().setExecutable(true)).isTrue();
        TestRedis.configure(registry);
        // Workers of other tests must not take these jobs or remove these containers.
        registry.add("spring.data.redis.database", () -> 2);
        registry.add("faas.sandbox.group", () -> GROUP);
        registry.add("faas.sandbox.docker", docker::toString);
    }

    @BeforeAll
    static void buildSandbox() throws Exception {
        SandboxContainers.buildImage();
    }

    @Autowired
    WebApplicationContext context;

    @Autowired
    ApiKeys keys;

    @Autowired
    FunctionStore functions;

    @Autowired
    JobStore store;

    @ParameterizedTest
    @ValueSource(strings = {"create", "start"})
    void callIsAnsweredSoonAlthoughDockerHangsOnce(String step) throws Exception {
        String name = "echo-" + step;
        functions.deploy("me", name, "public class Main { public static String handle(String input) { return input; } }");
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context)
                .defaultRequest(get("/").header("Authorization", "Bearer " + keys.add("me"))).build();
        String invoke = "/api/v1/functions/" + name + "/invoke";
        for (int i = 0; i < 600 && mvc.perform(post(invoke).content("0")).andReturn().getResponse().getStatus() != 200; i++) {
            Thread.sleep(50); // the function is still being built
        }

        Files.createFile(dir.resolve(step));
        Instant begin = Instant.now();
        MockHttpServletResponse response = mvc.perform(post(invoke).content("7")).andReturn().getResponse();
        Duration took = Duration.between(begin, Instant.now());

        assertThat(dir.resolve(step + ".hung")).as("the step did hang").exists();
        assertThat(response.getStatus()).as("after " + took).isEqualTo(200);
        assertThat(took).isLessThan(Duration.ofSeconds(15));
        JsonNode answer = Json.parse(response.getContentAsString());
        assertThat(answer.get("result")).isEqualTo(Json.parse("7"));
        assertThat(store.find("me", answer.get("id").asString()).orElseThrow().attempts()).as("the worker kept the job").isEqualTo(1);
        JsonNode metrics = Json.parse(mvc.perform(get("/api/v1/metrics")).andReturn().getResponse().getContentAsString());
        assertThat(metrics.get("sandboxRetries").get(step).asLong()).isEqualTo(1);
        // The one that never started is removed too. One stuck in "create" was never made.
        assertThat(SandboxContainers.existing(GROUP)).isEmpty();
    }
}
