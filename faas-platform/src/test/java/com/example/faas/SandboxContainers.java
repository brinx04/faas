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

    static List<String> existing() throws Exception {
        // Removal finishes just after the result is stored, so allow it a moment.
        List<String> names = List.of();
        for (int i = 0; i < 40; i++) {
            Process process = new ProcessBuilder("docker", "ps", "--all", "--quiet", "--filter", "label=faas.sandbox=faas-test").start();
            names = new String(process.getInputStream().readAllBytes()).lines().toList();
            if (names.isEmpty()) {
                break;
            }
            Thread.sleep(250);
        }
        return names;
    }
}
