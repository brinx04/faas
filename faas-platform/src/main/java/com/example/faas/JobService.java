package com.example.faas;

import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

@Service
public class JobService {

    private final BlockingQueue<Job> jobQueue = new LinkedBlockingQueue<>();
    private final RedisTemplate<String, Job> redisTemplate;

    private static final String JOB_KEY_PREFIX = "job:";

    private final AtomicLong totalJobs = new AtomicLong(0);
    private final AtomicLong runningJobs = new AtomicLong(0);
    private final AtomicLong completedJobs = new AtomicLong(0);

    public JobService(RedisTemplate<String, Job> redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public String submitJob(String code) {
        Job job = new Job(code);

        redisTemplate.opsForValue()
                .set(JOB_KEY_PREFIX + job.getJobId(), job);

        totalJobs.incrementAndGet();
        jobQueue.add(job);

        return job.getJobId();
    }

    public Job takeJob() throws InterruptedException {
        return jobQueue.take();
    }

    public Job getJob(String jobId) {
        return redisTemplate.opsForValue()
                .get(JOB_KEY_PREFIX + jobId);
    }

    public void updateJob(Job job) {

        redisTemplate.opsForValue()
                .set(JOB_KEY_PREFIX + job.getJobId(), job);

        if (job.getStatus() == JobStatus.RUNNING) {
            runningJobs.incrementAndGet();
        }

        if (job.getStatus() == JobStatus.COMPLETED) {
            runningJobs.decrementAndGet();
            completedJobs.incrementAndGet();
        }
    }

    public int getQueueSize() {
        return jobQueue.size();
    }

    public long getTotalJobs() {
        return totalJobs.get();
    }

    public long getRunningJobs() {
        return runningJobs.get();
    }

    public long getCompletedJobs() {
        return completedJobs.get();
    }
}
