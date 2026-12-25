package com.example.faas;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Limits applied to every job. They are set by whoever runs the service, never by a request.
 *
 * @param docker the docker command
 * @param group marks this service's containers; workers remove leftovers only from their own group
 * @param runtime container runtime, for example {@code runsc} for gVisor; empty for Docker's default
 * @param maxOutputBytes most that is kept of stdout, and separately of stderr
 * @param maxClassBytes most that the compiled classes of one function version may take up
 * @param startLimit how long creating and starting a container may each take before another one is tried. On an
 *     overloaded machine the slowest took 6.8 s, and a limit of 5 s replaced many that were only slow. One hang must
 *     still leave time to answer the caller of a function, who waits 30 s. See docs/RESULTS.md
 * @param compileLimit how long compiling may take, separate from the program's own time limit
 */
@ConfigurationProperties("faas.sandbox")
public record SandboxProperties(
        @DefaultValue("faas-sandbox") String image,
        @DefaultValue("docker") String docker,
        @DefaultValue("faas") String group,
        @DefaultValue("") String runtime,
        @DefaultValue("1") String cpus,
        @DefaultValue("256m") String memory,
        @DefaultValue("64") int processes,
        @DefaultValue("65536") int maxOutputBytes,
        @DefaultValue("524288") int maxClassBytes,
        @DefaultValue("10s") Duration startLimit,
        @DefaultValue("20s") Duration compileLimit) {
}
