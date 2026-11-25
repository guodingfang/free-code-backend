package com.free.ai.service;

/**
 * 日配额 + 单用户并发流上限。
 */
public interface QuotaService {

    QuotaTicket acquire(Long userId);

    void addTokens(QuotaTicket ticket, int tokens);

    void renew(QuotaTicket ticket);

    void release(QuotaTicket ticket);

    @lombok.Getter
    @lombok.AllArgsConstructor
    class QuotaTicket {
        private final Long userId;
        private final String lockKey;
        private final String token;
        private final String tokenKey;
        private final boolean lockHeld;
    }
}
