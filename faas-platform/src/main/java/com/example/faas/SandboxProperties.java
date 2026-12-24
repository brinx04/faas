package com.example.faas;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Limits applied to every job. They are set by whoever runs the service, never by a request.
 *
 * @param runtime container runtime, for example {@code runsc} for gVisor; empty for Docker's default
 * @param maxOutputBytes most that is kept of stdout, and separately of stderr
 */
@ConfigurationProperties("faas.sandbox")
public record SandboxProperties(
        @DefaultValue("faas-sandbox") String image,
        @DefaultValue("") String runtime,
        @DefaultValue("1") String cpus,
        @DefaultValue("256m") String memory,
        @DefaultValue("64") int processes,
        @DefaultValue("65536") int maxOutputBytes) {
}
