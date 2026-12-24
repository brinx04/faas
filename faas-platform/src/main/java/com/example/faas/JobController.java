package com.example.faas;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@CrossOrigin
public class JobController {

    private final JobService service;

    public JobController(JobService service) {
        this.service = service;
    }

    @PostMapping("/run")
    public Job run(@RequestBody Map<String, Object> body) {
        return service.submitJob(code(body), wholeNumber(body, "timeout", 3L));
    }

    @PostMapping("/run/batch")
    public List<Job> batch(@RequestBody Map<String, Object> body) {
        return service.submitBatch(code(body), wholeNumber(body, "count", null), wholeNumber(body, "timeout", 3L));
    }

    @GetMapping("/jobs")
    public List<Job> jobs() {
        return service.getAllJobs();
    }

    @ExceptionHandler
    ResponseEntity<Map<String, String>> invalid(InvalidJobException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler
    ResponseEntity<Map<String, String>> queueFull(QueueFullException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header(HttpHeaders.RETRY_AFTER, "5")
                .body(Map.of("error", e.getMessage()));
    }

    private static String code(Map<String, Object> body) {
        if (body.get("code") instanceof String code) {
            return code;
        }
        throw new InvalidJobException("code must be text");
    }

    private static long wholeNumber(Map<String, Object> body, String name, Long defaultValue) {
        Object value = body.get(name);
        if (value == null && defaultValue != null) {
            return defaultValue;
        }
        if (value instanceof Integer || value instanceof Long) {
            return ((Number) value).longValue();
        }
        throw new InvalidJobException(name + " must be a whole number");
    }
}
