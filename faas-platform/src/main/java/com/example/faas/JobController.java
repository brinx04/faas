package com.example.faas;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.faas.JobStore.Submission;

@RestController
@RequestMapping("/api/v1/jobs")
public class JobController {

    private static final int DEFAULT_TIMEOUT_SECONDS = 3;

    private final JobStore store;
    private final JobLimits limits;

    public JobController(JobStore store, JobLimits limits) {
        this.store = store;
        this.limits = limits;
    }

    /** Answers 202 with the new job, or 200 with the earlier one if the idempotency key was used before. */
    @PostMapping
    public ResponseEntity<Map<String, String>> submit(@RequestBody Map<String, Object> body,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        if (!(body.get("code") instanceof String code) || code.isBlank()) {
            throw new InvalidJobException("code must be text and not empty");
        }
        if (code.getBytes(StandardCharsets.UTF_8).length > limits.maxCodeBytes()) {
            throw new InvalidJobException("code must be at most " + limits.maxCodeBytes() + " bytes");
        }
        if (idempotencyKey != null && !idempotencyKey.matches("[\\x21-\\x7e]{1,200}")) {
            throw new InvalidJobException("Idempotency-Key must be 1 to 200 visible ASCII characters");
        }
        Submission submission = store.submit(code, timeout(body), idempotencyKey);
        return ResponseEntity.status(submission.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .location(URI.create("/api/v1/jobs/" + submission.jobId()))
                .body(Map.of("id", submission.jobId()));
    }

    private long timeout(Map<String, Object> body) {
        Object value = body.getOrDefault("timeoutSeconds", DEFAULT_TIMEOUT_SECONDS);
        if ((value instanceof Integer || value instanceof Long)
                && ((Number) value).longValue() >= 1 && ((Number) value).longValue() <= limits.maxTimeoutSeconds()) {
            return ((Number) value).longValue();
        }
        throw new InvalidJobException("timeoutSeconds must be a whole number from 1 to " + limits.maxTimeoutSeconds());
    }

    @GetMapping
    public List<Job> recent(@RequestParam(defaultValue = "50") int limit) {
        return store.recent(checkLimit(limit));
    }

    /** Jobs given up after every attempt was lost. */
    @GetMapping("/abandoned")
    public List<Job> abandoned(@RequestParam(defaultValue = "50") int limit) {
        return store.abandoned(checkLimit(limit));
    }

    @GetMapping("/{id}")
    public ResponseEntity<Job> status(@PathVariable String id) {
        return ResponseEntity.of(store.find(id));
    }

    /** Answers 200 if the job is cancelled now, or 409 if it had already ended another way. */
    @PostMapping("/{id}/cancel")
    public ResponseEntity<Map<String, String>> cancel(@PathVariable String id) {
        return store.cancel(id)
                .map(status -> ResponseEntity.status(status == JobStatus.CANCELLED ? HttpStatus.OK : HttpStatus.CONFLICT)
                        .body(Map.of("id", id, "status", status.name())))
                .orElse(ResponseEntity.notFound().build());
    }

    private static int checkLimit(int limit) {
        if (limit < 1 || limit > 200) {
            throw new InvalidJobException("limit must be from 1 to 200");
        }
        return limit;
    }
}
