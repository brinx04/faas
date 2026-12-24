package com.example.faas;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class StatusController {

    private final JobStore store;
    private final WorkerProperties worker;

    public StatusController(JobStore store, WorkerProperties worker) {
        this.store = store;
        this.worker = worker;
    }

    /** 503 while Redis is away, because no job can be accepted then. */
    @GetMapping("/health")
    public ResponseEntity<Map<String, String>> health() {
        return store.available()
                ? ResponseEntity.ok(Map.of("status", "UP"))
                : ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("status", "DOWN", "redis", "DOWN"));
    }

    @GetMapping("/metrics")
    public JobStore.Metrics metrics() {
        return store.metrics(worker.lease());
    }
}
