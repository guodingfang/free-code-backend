package com.free.page.controller;

import com.free.common.exception.BusinessException;
import com.free.page.model.dto.PageCreateDTO;
import com.free.page.service.PageAclService;
import com.free.page.service.PageBootstrapService;
import com.free.page.service.PagePublicMenuService;
import com.free.page.service.PagePublicService;
import com.free.page.service.PageService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * POST /api/pages/create：moduleId 缺失必须 1001，不能退回「先建页面、再单独归属模块」。
 */
class PageControllerCreateTest {

    private final PageService pageService = mock(PageService.class);
    private final PageBootstrapService bootstrapService = mock(PageBootstrapService.class);
    private final PagePublicService publicService = mock(PagePublicService.class);
    private final PagePublicMenuService menuService = mock(PagePublicMenuService.class);
    private final PageAclService aclService = mock(PageAclService.class);
    private final PageController controller =
            new PageController(pageService, bootstrapService, publicService, menuService, aclService);

    @Test
    void createWithoutModuleIdIsRejected() {
        PageCreateDTO dto = new PageCreateDTO();
        dto.setName("无模块页面");

        assertThatThrownBy(() -> controller.create(dto))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1001);
        verifyNoInteractions(pageService);
    }
}
