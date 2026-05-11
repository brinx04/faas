package com.example.faas;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequiredArgsConstructor
@CrossOrigin
public class MetricsController {

    private final JobService jobService;

    @GetMapping("/metrics")
    public Map<String, Object> metrics() {

        List<Job> jobs = jobService.getAllJobs();

        long running = jobs.stream()
                .filter(j -> j.getStatus() == JobStatus.RUNNING)
                .count();

        long completed = jobs.stream()
                .filter(j -> j.getStatus() == JobStatus.COMPLETED)
                .count();

        long failed = jobs.stream()
                .filter(j -> j.getStatus() == JobStatus.FAILED)
                .count();

        long timeouts = jobs.stream()
                .filter(j -> j.getStatus() == JobStatus.TIMEOUT)
                .count();

        long avgTime = (long) jobs.stream()
                .filter(j -> j.getExecutionTimeMs() > 0)
                .mapToLong(Job::getExecutionTimeMs)
                .average()
                .orElse(0);

        return Map.of(
                "workerCount", 4,
                "queueSize", jobService.getQueueSize(),
                "runningJobs", running,
                "completedJobs", completed,
                "failedJobs", failed,
                "timeouts", timeouts,
                "totalJobs", jobs.size(),
                "avgExecutionTimeMs", avgTime
        );
    }
}
