package io.github.xxd763795151.kcu.beans.vo;

public record GroupOffsetResult(String topic, int partition, String offset, boolean success, String error) {}
