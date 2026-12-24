package com.example.faas;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

import org.springframework.stereotype.Service;

@Service
public class JobService {

    private final JobLimits limits;
    private final BlockingQueue<Job> queue;
    /** In submission order. Every access holds its lock. */
    private final Map<String, Job> store = new LinkedHashMap<>();

    public JobService(JobLimits limits) {
        this.limits = limits;
        this.queue = new LinkedBlockingQueue<>(limits.queueCapacity());
    }

    public Job submitJob(String code, long timeoutSeconds) {
        return submitBatch(code, 1, timeoutSeconds).getFirst();
    }

    /** Accepts all the jobs or none of them. */
    public List<Job> submitBatch(String code, long count, long timeoutSeconds) {
        if (code == null || code.isBlank()) {
            throw new InvalidJobException("code must not be empty");
        }
        if (code.getBytes(StandardCharsets.UTF_8).length > limits.maxCodeBytes()) {
            throw new InvalidJobException("code must be at most " + limits.maxCodeBytes() + " bytes");
        }
        requireBetween("timeout", timeoutSeconds, limits.maxTimeoutSeconds());
        requireBetween("count", count, limits.maxBatch());

        synchronized (store) {
            // Only this block adds to the queue, so the room seen here cannot shrink before the adds.
            if (queue.remainingCapacity() < count) {
                throw new QueueFullException();
            }
            List<Job> jobs = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                Job job = new Job(code, timeoutSeconds);
                store.put(job.getId(), job);
                queue.add(job);
                jobs.add(job);
            }
            return jobs;
        }
    }

    private static void requireBetween(String name, long value, int max) {
        if (value < 1 || value > max) {
            throw new InvalidJobException(name + " must be between 1 and " + max);
        }
    }

    public Job takeJob() throws InterruptedException {
        return queue.take();
    }

    public List<Job> getAllJobs() {
        synchronized (store) {
            return new ArrayList<>(store.values());
        }
    }

    public int getQueueSize() {
        return queue.size();
    }
}
