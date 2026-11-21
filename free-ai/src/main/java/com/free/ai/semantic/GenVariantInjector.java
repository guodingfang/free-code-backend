package com.free.ai.semantic;

import com.free.ai.service.GenVariantService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 把「已采纳的变体」拼进页面场景的 user 消息。
 * <p>
 * 注入位置选在用户消息末尾而不是 system prompt：
 * system prompt 是版本化的静态文件（可 review、可 diff），
 * 混合动态内容会让「这一版 prompt 到底长什么样」变得不可追溯。
 * <p>
 * 无已采纳变体时**零改动**（返回原消息），保证不开启自治时行为与之前完全一致。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GenVariantInjector {

    private final GenVariantService genVariantService;

    /**
     * @param message 原始用户消息
     * @return 追加了变体指令的消息；没有变体时原样返回
     */
    public String apply(String message) {
        if (!StringUtils.hasText(message)) {
            return message;
        }
        List<String> contents;
        try {
            contents = genVariantService.adoptedContents();
        } catch (RuntimeException e) {
            log.debug("读取已采纳变体失败，本次不注入: {}", e.getMessage());
            return message;
        }
        if (contents.isEmpty()) {
            return message;
        }
        StringBuilder builder = new StringBuilder(message);
        builder.append("\n\n[额外要求]\n");
        for (String content : contents) {
            builder.append("- ").append(content).append('\n');
        }
        String result = builder.toString();
        // 留一条可核对的证据：注入会让后续生成行为变化，出问题要能定位是哪几条变体
        log.info("已注入 {} 条采纳变体，prompt 长度 {} → {}", contents.size(),
                message.length(), result.length());
        return result;
    }
}
