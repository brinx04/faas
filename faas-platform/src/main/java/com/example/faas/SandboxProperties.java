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
 * @param startLimit how long creating and starting a container may each take before another one is tried. The slowest
 *     of 16,155 took 1.5 s, with 12 at once on 4 cores. Two of these for each of two containers must stay well below
 *     the 30 s that a caller of a function waits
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
        @DefaultValue("5s") Duration startLimit,
        @DefaultValue("20s") Duration compileLimit) {
}
