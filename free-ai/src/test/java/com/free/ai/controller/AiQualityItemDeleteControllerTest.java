package com.free.ai.controller;

import com.free.ai.service.ItemEffectService;
import com.free.ai.service.ItemService;
import com.free.ai.service.MemoryUsageService;
import com.free.common.core.R;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 删除端点：缺参 1001、不存在 1100、正常与批量透传；权限注解由 @RequirePerm 统一处理。
 */
class AiQualityItemDeleteControllerTest {

    private final ItemService itemService = mock(ItemService.class);
    private final ItemEffectService itemEffectService = mock(ItemEffectService.class);
    private final MemoryUsageService memoryUsageService = mock(MemoryUsageService.class);
    private final AiQualityItemController controller =
            new AiQualityItemController(itemService, itemEffectService, memoryUsageService);

    @Test
    void deleteRequiresId() {
        R<?> result = controller.delete(Map.of());

        assertThat(result.getCode()).isEqualTo(1001);
        verify(itemService, never()).delete(any(), any());
    }

    @Test
    void deleteMissingItemReturnsNotFound() {
        when(itemService.delete("nope", null))
                .thenThrow(new IllegalArgumentException("项不存在: nope"));

        R<?> result = controller.delete(Map.of("id", "nope"));

        assertThat(result.getCode()).isEqualTo(1100);
        assertThat(result.getMessage()).contains("项不存在");
    }

    @Test
    void deleteReturnsServiceResult() {
        when(itemService.delete("id-1", null))
                .thenReturn(Map.of("id", "id-1", "deleted", true));

        R<?> result = controller.delete(Map.of("id", "id-1"));

        assertThat(result.getCode()).isZero();
        assertThat(result.getData()).isEqualTo(Map.of("id", "id-1", "deleted", true));
    }

    @Test
    void deleteBatchRequiresNonEmptyIds() {
        R<?> result = controller.deleteBatch(Map.of("ids", List.of(" ")));

        assertThat(result.getCode()).isEqualTo(1001);
        verify(itemService, never()).deleteBatch(anyList(), any());
    }

    @Test
    void deleteBatchPassesTrimmedIds() {
        when(itemService.deleteBatch(List.of("a", "b"), null))
                .thenReturn(Map.of("total", 2, "succeeded", 2, "failed", 0, "results", List.of()));

        R<?> result = controller.deleteBatch(Map.of("ids", List.of(" a ", "b")));

        assertThat(result.getCode()).isZero();
        verify(itemService).deleteBatch(List.of("a", "b"), null);
    }
}
