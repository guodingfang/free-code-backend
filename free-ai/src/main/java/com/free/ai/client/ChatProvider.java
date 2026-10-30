package com.free.ai.client;

import reactor.core.publisher.Flux;

public interface ChatProvider {

    Flux<ChatChunk> stream(ChatRequest request);
}
