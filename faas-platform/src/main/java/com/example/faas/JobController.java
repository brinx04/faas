package com.example.faas;

import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@CrossOrigin
public class JobController {

    private final JobService service;

    public JobController(JobService service) {
        this.service = service;
    }

    @PostMapping("/run")
    public Job run(@RequestBody Map<String, Object> body) {
        return service.submitJob(
                (String) body.get("code"),
                ((Number) body.getOrDefault("timeout", 3)).longValue()
        );
    }

    @PostMapping("/run/batch")
    public List<Job> batch(@RequestBody Map<String, Object> body) {
        return service.submitBatch(
                (String) body.get("code"),
                ((Number) body.get("count")).intValue(),
                ((Number) body.getOrDefault("timeout", 3)).longValue()
        );
    }

    // ✅ FIXED: correct method name
    @GetMapping("/jobs")
    public List<Job> jobs() {
        return service.getAllJobs();
    }
}
