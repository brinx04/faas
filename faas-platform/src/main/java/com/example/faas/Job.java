package com.example.faas;

import lombok.Data;
import lombok.NoArgsConstructor;
import java.util.UUID;

@Data
@NoArgsConstructor
public class Job {
    private String jobId;
    private String code;
    private JobStatus status;
    private String result;

    public Job(String code) {
        this.jobId = UUID.randomUUID().toString();
        this.code = code;
        this.status = JobStatus.PENDING;
        this.result = "";
    }
}
