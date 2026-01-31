package com.example.faas;

import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

@RestController
public class JobController {

    private static final int WORKER_COUNT = 4;

    private final JobService jobService;

    public JobController(JobService jobService) {
        this.jobService = jobService;
    }

    // Submit job
    @PostMapping("/run")
    public String runCode(@RequestBody String code) {
        return "Job Submitted! ID: " + jobService.submitJob(code);
    }

    // Job status
    @GetMapping("/status/{jobId}")
    public Job getStatus(@PathVariable String jobId) {
        return jobService.getJob(jobId);
    }

    // Metrics endpoint
    @GetMapping("/metrics")
    public Map<String, Object> metrics() {

        Map<String, Object> metrics = new HashMap<>();

        metrics.put("workerCount", WORKER_COUNT);
        metrics.put("queueSize", jobService.getQueueSize());
        metrics.put("totalJobs", jobService.getTotalJobs());
        metrics.put("runningJobs", jobService.getRunningJobs());
        metrics.put("completedJobs", jobService.getCompletedJobs());

        return metrics;
    }
}
