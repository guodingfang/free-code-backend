package com.free.ai.service;

import java.util.Map;

/**
 * 效果回写：把「这条还在生效」变成「它到底有没有用」。
 * <p>
 * 这是整个自成长闭环里最容易断的一环 —— 断了之后，"学习"就退化成
 * "反复试、凭记忆判断"，而这正是这块之前一直原地打转的原因。
 * <p>
 * <b>口径必须说清楚</b>：这里是<b>相关性</b>（注入组 vs 基线组的错误率差），
 * 不是因果。A/B 双臂已移除（判不出来），所以自动退役只作为"止血"手段，
 * 页面上要标明两者的区别。
 */
public interface ItemEffectService {

    /**
     * 回写所有到期的效果；变差的自动退役（只对机械可判定的自动项）。
     *
     * @return {checked, effective, noEffect, worse, pending, retired}
     */
    Map<String, Object> writebackEffects();
}
