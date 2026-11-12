package com.free.ai.service;

import com.free.ai.model.dto.PagePlanConfirmDTO;
import com.free.ai.model.dto.PagePlanDTO;
import com.free.ai.model.document.AiPageDraftDoc;
import com.free.ai.model.vo.PagePlanActionVO;
import com.free.ai.model.vo.PagePlanVO;

/**
 * 先规划后生成。
 */
public interface PagePlanService {

    PagePlanVO plan(PagePlanDTO dto, Long userId);

    PagePlanActionVO confirm(PagePlanConfirmDTO dto, Long userId);

    PagePlanActionVO reject(String planId, Long userId);

    AiPageDraftDoc getOwned(String planId, Long userId);
}
