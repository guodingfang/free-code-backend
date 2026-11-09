package com.free.ai.client.chat;

public record MappedError(int code, String message, boolean retryable) {
}
