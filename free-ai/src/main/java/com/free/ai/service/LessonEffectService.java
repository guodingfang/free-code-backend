package com.free.ai.service;

import java.util.Map;

/**
 * 规则效果回写：把「这条规则在生效」变成「这条规则到底有没有用」。
 * <p>
 * 这是整个自成长闭环里最容易断的一环 —— 断了之后，"学习"就退化成
 * "反复试、凭记忆判断"，而这正是这块之前一直原地打转的原因。
 * <p>
 * <b>口径必须说清楚</b>：这里是<b>相关性</b>（注入组 vs 未注入组的错误率差），
 * 不是因果。真正的因果结论只能靠"同一批题跑开/关两臂"的对照。
 * 所以自动退役只作为"止血"手段，页面上要标明两者的区别。
 */
public interface LessonEffectService {

    /**
     * 回写所有到期的规则效果；变差的自动退役。
     *
     * @return {checked, effective, noEffect, worse, pending, retired}
     */
    Map<String, Object> writebackEffects();
}
