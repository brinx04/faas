package com.example.faas.dto;

import lombok.Data;

@Data
public class BatchRunRequest {
    private String code;
    private int count;
    private long timeout = 5;
}
