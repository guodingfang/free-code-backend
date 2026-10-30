package com.free.ai.client;

public record MappedError(int code, String message, boolean retryable) {
}
