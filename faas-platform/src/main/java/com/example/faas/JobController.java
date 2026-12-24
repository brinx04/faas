package com.example.faas;

import java.net.URI;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.faas.JobStore.Submission;

@RestController
@RequestMapping("/api/v1/jobs")
public class JobController {

    private final JobStore store;
    private final JobLimits limits;

    public JobController(JobStore store, JobLimits limits) {
        this.store = store;
        this.limits = limits;
    }

    /** Answers 202 with the new job, or 200 with the earlier one if the idempotency key was used before. */
    @PostMapping
    public ResponseEntity<Map<String, String>> submit(@RequestAttribute(ApiKeyCheck.OWNER) String owner,
            @RequestBody Map<String, Object> body,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        String code = limits.checkCode(body.get("code"));
        Submission submission = store.submit(owner, code,
                limits.checkTimeout(body.getOrDefault("timeoutSeconds", JobLimits.DEFAULT_TIMEOUT_SECONDS)),
                JobLimits.checkKey(idempotencyKey));
        return ResponseEntity.status(submission.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .location(URI.create("/api/v1/jobs/" + submission.jobId()))
                .body(Map.of("id", submission.jobId()));
    }

    @GetMapping
    public List<Job> recent(@RequestAttribute(ApiKeyCheck.OWNER) String owner,
            @RequestParam(defaultValue = "50") int limit) {
        return store.recent(owner, checkLimit(limit));
    }

    /** Jobs given up after every attempt was lost. */
    @GetMapping("/abandoned")
    public List<Job> abandoned(@RequestAttribute(ApiKeyCheck.OWNER) String owner,
            @RequestParam(defaultValue = "50") int limit) {
        return store.abandoned(owner, checkLimit(limit));
    }

    @GetMapping("/{id}")
    public ResponseEntity<Job> status(@RequestAttribute(ApiKeyCheck.OWNER) String owner, @PathVariable String id) {
        return ResponseEntity.of(store.find(owner, id));
    }

    /** Answers 200 if the job is cancelled now, or 409 if it had already ended another way. */
    @PostMapping("/{id}/cancel")
    public ResponseEntity<Map<String, String>> cancel(@RequestAttribute(ApiKeyCheck.OWNER) String owner,
            @PathVariable String id) {
        return store.cancel(owner, id)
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
