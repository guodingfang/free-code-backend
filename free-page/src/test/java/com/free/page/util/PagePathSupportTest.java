package com.free.page.util;

import com.free.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 规范化规则必须与前端 {@code normalizePagePath} 逐字一致，这组用例是前后端契约。
 */
class PagePathSupportTest {

    @Test
    void normalizeTrimsLowercasesAndCollapsesSlashes() {
        assertThat(PagePathSupport.normalize(" Positon-overview ")).isEqualTo("positon-overview");
        assertThat(PagePathSupport.normalize("/home/")).isEqualTo("home");
        assertThat(PagePathSupport.normalize("a//b")).isEqualTo("a/b");
        assertThat(PagePathSupport.normalize("A/B//C/")).isEqualTo("a/b/c");
        assertThat(PagePathSupport.normalize("//")).isEmpty();
        assertThat(PagePathSupport.normalize("")).isEmpty();
        assertThat(PagePathSupport.normalize(null)).isEmpty();
        assertThat(PagePathSupport.normalize("HOME")).isEqualTo("home");
    }

    @Test
    void validateAcceptsLegacyMixedCaseAndNestedSegments() {
        assertThat(PagePathSupport.normalizeAndValidate("private-data-management/Positon-overview"))
                .isEqualTo("private-data-management/positon-overview");
        assertThat(PagePathSupport.normalizeAndValidate("v1.2/list")).isEqualTo("v1.2/list");
    }

    @Test
    void blankPathIsAllowedAndMeansClear() {
        assertThat(PagePathSupport.normalizeAndValidate(null)).isEmpty();
        assertThat(PagePathSupport.normalizeAndValidate("   ")).isEmpty();
        assertThat(PagePathSupport.normalizeAndValidate("///")).isEmpty();
    }

    @Test
    void validateRejectsDotSegments() {
        assertThatThrownBy(() -> PagePathSupport.normalizeAndValidate("a/./b"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不能包含 . 或 ..");
        assertThatThrownBy(() -> PagePathSupport.normalizeAndValidate("a/../b"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不能包含 . 或 ..");
    }

    @Test
    void validateRejectsIllegalCharacters() {
        assertThatThrownBy(() -> PagePathSupport.normalizeAndValidate("a b"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("只能包含");
        assertThatThrownBy(() -> PagePathSupport.normalizeAndValidate("页面/首页"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("只能包含");
        assertThatThrownBy(() -> PagePathSupport.normalizeAndValidate("a?b=1"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("只能包含");
    }

    @Test
    void validateRejectsTooLongPath() {
        String longPath = "a".repeat(PagePathSupport.MAX_PATH_LENGTH + 1);
        assertThatThrownBy(() -> PagePathSupport.normalizeAndValidate(longPath))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("最长");
    }

    @Test
    void slugFromCodeConvertsCamelAndUnderscores() {
        assertThat(PagePathSupport.slugFromCode("newEnergyShaanxi")).isEqualTo("new-energy-shaanxi");
        assertThat(PagePathSupport.slugFromCode("trading_unit_list")).isEqualTo("trading-unit-list");
        assertThat(PagePathSupport.slugFromCode("HTTPServer")).isEqualTo("http-server");
        assertThat(PagePathSupport.slugFromCode("ds1")).isEqualTo("ds1");
        assertThat(PagePathSupport.slugFromCode("  ")).isNull();
        assertThat(PagePathSupport.slugFromCode(null)).isNull();
    }

    @Test
    void slugFromCodeIsIdempotentForAlreadyKebabCodes() {
        assertThat(PagePathSupport.slugFromCode("new-energy-shaanxi")).isEqualTo("new-energy-shaanxi");
    }

    @Test
    void validateSlugRejectsBadShape() {
        assertThat(PagePathSupport.normalizeAndValidateSlug(" New-Energy ")).isEqualTo("new-energy");
        assertThatThrownBy(() -> PagePathSupport.normalizeAndValidateSlug("新模块"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("只能包含");
        assertThatThrownBy(() -> PagePathSupport.normalizeAndValidateSlug("-lead"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("只能包含");
        assertThatThrownBy(() -> PagePathSupport.normalizeAndValidateSlug("  "))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不能为空");
    }
}
