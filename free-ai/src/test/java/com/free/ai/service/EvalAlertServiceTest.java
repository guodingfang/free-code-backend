package com.free.ai.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EvalAlertServiceTest {

    @Test
    void signsDingTalkWebhookWithTimestamp() throws Exception {
        String url = EvalAlertService.dingTalkSignedUrl(
                "https://oapi.dingtalk.com/robot/send?access_token=test", "secret");

        assertThat(url).contains("access_token=test");
        assertThat(url).contains("&timestamp=");
        assertThat(url).contains("&sign=");
    }
}
