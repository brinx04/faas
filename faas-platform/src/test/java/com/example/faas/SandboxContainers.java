package com.example.faas;

import java.util.List;

/** Asks Docker which sandbox containers exist in any state, independently of the code under test. */
final class SandboxContainers {

    private SandboxContainers() {
    }

    static void buildImage() throws Exception {
        Process build = new ProcessBuilder("docker", "build", "-q", "-t", "faas-sandbox", "../faas-sandbox").inheritIO().start();
        if (build.waitFor() != 0) {
            throw new IllegalStateException("These tests need Docker, and the sandbox image did not build");
        }
    }

    static List<String> names() throws Exception {
        return names("faas-test");
    }

    private static List<String> names(String group) throws Exception {
        return docker("ps", "--all", "--filter", "label=faas.sandbox=" + group, "--format", "{{.Names}}")
                .lines().toList();
    }

    static boolean isRunning(String name) throws Exception {
        return docker("ps", "--filter", "name=" + name, "--format", "{{.Names}}").contains(name);
    }

    /** A container like the ones a worker makes, which waits for source code that never comes. */
    static String startEndless(String worker) throws Exception {
        String name = "faas." + worker + "." + java.util.UUID.randomUUID();
        docker("run", "--detach", "--interactive", "--name", name, "--label", "faas.sandbox=faas-test", "faas-sandbox", "120", "run");
        return name;
    }

    private static String docker(String... args) throws Exception {
        List<String> command = new java.util.ArrayList<>(List.of("docker"));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        return new String(process.getInputStream().readAllBytes());
    }

    static List<String> existing() throws Exception {
        return existing("faas-test");
    }

    static List<String> existing(String group) throws Exception {
        // Removal finishes just after the result is stored, so allow it a moment.
        List<String> names = List.of();
        for (int i = 0; i < 40; i++) {
            names = names(group);
            if (names.isEmpty()) {
                break;
            }
            Thread.sleep(250);
        }
        return names;
    }
}
