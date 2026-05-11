package com.example.faas.dto;

public class BatchRequest {
    private int count;
    private String code;
    private Integer timeout;

    public int getCount() {
        return count;
    }

    public String getCode() {
        return code;
    }

    public Integer getTimeout() {
        return timeout;
    }
}
