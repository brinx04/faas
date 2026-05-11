package com.example.faas;

import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

@Service
public class JobService {

    private final BlockingQueue<Job> queue = new LinkedBlockingQueue<>();
    private final Map<String, Job> store = new LinkedHashMap<>();

    /* =======================
       SUBMISSION
       ======================= */

    public Job submitJob(String code, long timeoutSeconds) {
        Job job = new Job(code, timeoutSeconds);
        store.put(job.getId(), job);
        queue.offer(job);
        return job;
    }

    public List<Job> submitBatch(String code, int count, long timeoutSeconds) {
        List<Job> jobs = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            jobs.add(submitJob(code, timeoutSeconds));
        }
        return jobs;
    }

    /* =======================
       WORKERS
       ======================= */

    public Job takeJob() throws InterruptedException {
        return queue.take();
    }

    public void update(Job job) {
        store.put(job.getId(), job);
    }

    /* =======================
       READ APIs (IMPORTANT)
       ======================= */

    public List<Job> getAllJobs() {
        return new ArrayList<>(store.values());
    }

    public int getQueueSize() {
        return queue.size();
    }
}
