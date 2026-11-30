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
 * <p>
 * ⚠️ <b>只改传进来的字符串，绝不改 {@code dto.getMessage()}</b>：
 * 那个字段会被持久化成用户消息、还会当范例池的检索键。历史上直接改它导致
 * "用户消息里凭空多出一段系统指令"，而且范例池按被污染的文本检索，越搜越偏。
 * 调用方现在把原消息传进来、把返回值单独用。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GenVariantInjector {

    private final GenVariantService genVariantService;

    /** 已采纳的变体正文；读失败返回空列表（注入是增强，不能阻塞生成） */
    public List<String> contents() {
        try {
            List<String> contents = genVariantService.adoptedContents();
            return contents == null ? List.of() : contents;
        } catch (RuntimeException e) {
            log.debug("读取已采纳变体失败，本次不注入: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * @param message 原始用户消息
     * @return 追加了变体指令的消息；没有变体时原样返回
     */
    public String apply(String message) {
        return apply(message, contents());
    }

    /**
     * 用调用方已经读好的变体拼装。
     * <p>
     * 为什么多一个重载：同一次生成里 {@code AssetGateway} 也要用这份内容做互斥去重。
     * 两边各查一次 Mongo 不只是浪费，更危险的是两次读之间变体状态可能变
     * （A/B 正在跑时状态会被自动改写），于是"去重时以为没有、拼装时又有了"。
     * 一次读取、两处使用，才有一致的结论。
     */
    public String apply(String message, List<String> contents) {
        if (!StringUtils.hasText(message)) {
            return message;
        }
        if (contents == null || contents.isEmpty()) {
            return message;
        }
        StringBuilder builder = new StringBuilder(message);
        builder.append("\n\n[额外要求]\n");
        for (String content : contents) {
            if (StringUtils.hasText(content)) {
                builder.append("- ").append(content).append('\n');
            }
        }
        String result = builder.toString();
        // 留一条可核对的证据：注入会让后续生成行为变化，出问题要能定位是哪几条变体
        log.info("已注入 {} 条采纳变体，prompt 长度 {} → {}", contents.size(),
                message.length(), result.length());
        return result;
    }
}
