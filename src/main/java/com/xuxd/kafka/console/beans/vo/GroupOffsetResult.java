package com.xuxd.kafka.console.beans.vo;

public record GroupOffsetResult(String topic, int partition, String offset, boolean success, String error) {}
