package com.xuxd.kafka.console.beans.dto;

public record GroupOffsetInput(String topic, Integer partition, String offset) {}
