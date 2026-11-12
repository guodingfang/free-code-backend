package com.free.page.client.system;

import com.free.common.client.AbstractAuditClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

/**
 * free-page → free-system 审计日志。
 */
@Component
public class AuditClient extends AbstractAuditClient {

    public AuditClient(@Qualifier("loadBalancedRestTemplate") RestTemplate restTemplate,
                       @Value("${internal.token:}") String internalToken) {
        super(restTemplate, internalToken);
    }
}
