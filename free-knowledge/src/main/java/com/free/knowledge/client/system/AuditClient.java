package com.free.knowledge.client.system;

import com.free.common.client.AbstractAuditClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

/**
 * free-knowledge → free-system 审计日志。
 */
@Component
public class AuditClient extends AbstractAuditClient {

    public AuditClient(@Qualifier("loadBalancedRestTemplate") RestTemplate restTemplate,
                       @Value("${internal.token-for-system:${INTERNAL_TOKEN:}}") String internalToken) {
        super(restTemplate, internalToken);
    }
}
