package com.free.knowledge.client.system;

import com.free.common.client.AbstractUserRoleClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

/**
 * free-knowledge → free-system 的用户角色查询。
 */
@Component
public class UserRoleClient extends AbstractUserRoleClient {

    public UserRoleClient(@Qualifier("loadBalancedRestTemplate") RestTemplate restTemplate,
                          @Value("${internal.token-for-system:${INTERNAL_TOKEN:}}") String internalToken) {
        super(restTemplate, internalToken);
    }
}
