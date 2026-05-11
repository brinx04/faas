package com.example.faas.dto;

import lombok.Data;

@Data
public class RunRequest {
    private String code;
    private long timeout = 5;
}
