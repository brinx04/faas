package com.example.faas;

import java.util.Map;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.faas.JobStore.Storage;

@RestController
@RequestMapping("/api/v1")
public class StatusController {

    private final JobStore store;
    private final WorkerProperties worker;

    public StatusController(JobStore store, WorkerProperties worker) {
        this.store = store;
        this.worker = worker;
    }

    /**
     * The only path that needs no API key.
     * 503 and DOWN while Redis is away. 200 and STORAGE_FULL while new work is refused: running jobs still
     * finish and results can still be read, so restarting the service would not help.
     */
    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() {
        try {
            Storage storage = store.storage();
            return ResponseEntity.ok(Map.of("status", storage.acceptingWork() ? "UP" : "STORAGE_FULL", "storage", storage));
        } catch (DataAccessException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("status", "DOWN", "redis", "DOWN"));
        }
    }

    @GetMapping("/metrics")
    public JobStore.Metrics metrics(@RequestAttribute(ApiKeyCheck.OWNER) String owner) {
        return store.metrics(owner, worker.lease());
    }
}
