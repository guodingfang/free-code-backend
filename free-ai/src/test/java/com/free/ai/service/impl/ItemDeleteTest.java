package com.free.ai.service.impl;

import com.free.ai.config.AiProperties;
import com.free.ai.model.document.AiQualityItem;
import com.free.ai.repository.AiQualityItemRepository;
import com.free.ai.semantic.AssetGateway;
import com.free.ai.semantic.ItemSelector;
import com.free.ai.service.ItemMinerService;
import com.free.ai.support.AiJson;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 记忆项删除：物理删除、缓存失效、不存在报错、批量逐条继续。
 */
class ItemDeleteTest {

    private final AiQualityItemRepository repository = mock(AiQualityItemRepository.class);
    private final ItemMinerService miner = mock(ItemMinerService.class);
    private final ItemSelector selector = mock(ItemSelector.class);
    private final AssetGateway assetGateway = mock(AssetGateway.class);
    private final AiJson aiJson = new AiJson();
    private final AiProperties properties = new AiProperties();

    private final Map<String, AiQualityItem> store = new HashMap<>();

    private ItemServiceImpl service() {
        when(repository.findById(anyString()))
                .thenAnswer(inv -> Optional.ofNullable(store.get(inv.getArgument(0))));
        doAnswer(inv -> {
            store.remove(inv.getArgument(0));
            return null;
        }).when(repository).deleteById(anyString());
        return new ItemServiceImpl(repository, miner, selector, assetGateway, aiJson, properties);
    }

    private AiQualityItem seed(String id) {
        AiQualityItem item = new AiQualityItem();
        item.setId(id);
        item.setType(AiQualityItem.TYPE_RULE);
        item.setStatus(AiQualityItem.STATUS_ACTIVE);
        item.setSource(AiQualityItem.SOURCE_MANUAL);
        item.setTitle("标题-" + id);
        item.setText("这是一条用于测试删除的记忆规则");
        item.setLayers(List.of("act"));
        item.setVersion(1);
        item.setCreatedAt(LocalDateTime.now());
        store.put(id, item);
        return item;
    }

    @Test
    void deleteRemovesItemAndInvalidatesSelectorCache() {
        seed("id-1");
        ItemServiceImpl service = service();

        Map<String, Object> result = service.delete("id-1", "admin");

        assertThat(result).containsEntry("id", "id-1").containsEntry("deleted", true);
        assertThat(store).doesNotContainKey("id-1");
        verify(repository).deleteById("id-1");
        // 缓存不失效的话，已删的 active 规则会继续注入到后续生成
        verify(selector).invalidate();
    }

    @Test
    void deleteMissingItemFailsWithoutTouchingRepository() {
        ItemServiceImpl service = service();

        assertThatThrownBy(() -> service.delete("nope", "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("项不存在");
        verify(repository, never()).deleteById(anyString());
        verify(selector, never()).invalidate();
    }

    @Test
    void deleteBlankIdIsRejected() {
        ItemServiceImpl service = service();

        assertThatThrownBy(() -> service.delete("  ", "admin"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("id 不能为空");
        verify(repository, never()).deleteById(anyString());
    }

    @Test
    void deleteBatchContinuesAfterFailure() {
        seed("id-a");
        seed("id-b");
        ItemServiceImpl service = service();

        Map<String, Object> result = service.deleteBatch(List.of("id-a", "missing", "id-b"), "admin");

        assertThat(result).containsEntry("total", 3)
                .containsEntry("succeeded", 2)
                .containsEntry("failed", 1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("results");
        assertThat(rows).hasSize(3);
        assertThat(rows.get(0)).containsEntry("id", "id-a").containsEntry("ok", true);
        assertThat(rows.get(1)).containsEntry("id", "missing").containsEntry("ok", false);
        assertThat(rows.get(1).get("message")).asString().contains("项不存在");
        assertThat(rows.get(2)).containsEntry("id", "id-b").containsEntry("ok", true);
        assertThat(store).isEmpty();
        verify(selector, org.mockito.Mockito.times(2)).invalidate();
    }

    @Test
    void deleteBatchEmptyListReturnsZeroCounts() {
        ItemServiceImpl service = service();

        Map<String, Object> result = service.deleteBatch(List.of(), "admin");

        assertThat(result).containsEntry("total", 0)
                .containsEntry("succeeded", 0)
                .containsEntry("failed", 0);
        assertThat((List<?>) result.get("results")).isEmpty();
    }
}
