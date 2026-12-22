package com.free.page.convert;

import com.free.page.model.entity.PgPage;
import com.free.page.model.entity.PgPageEnv;
import com.free.page.model.entity.PgPageVersion;
import com.free.page.model.vo.PageEnvVO;
import com.free.page.model.vo.PageMetaVO;
import com.free.page.model.vo.PageVersionVO;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class PageConverterTest {

    private final PageConverter converter = Mappers.getMapper(PageConverter.class);

    @Test
    void metaVOStringifiesIdsAndLeavesDerivedFieldsNull() {
        PgPage page = new PgPage();
        page.setId(100L);
        page.setName("客户画像");
        page.setStatus("published");
        page.setVersion("1.0.3");
        page.setAuthorId(9L);
        page.setAuthor("张三");
        page.setModuleId(7L);
        page.setDeleted(0);
        page.setCreatedAt(LocalDateTime.of(2026, 1, 1, 10, 0, 0));

        PageMetaVO vo = converter.toMetaVO(page);

        assertThat(vo.getId()).isEqualTo("100");
        assertThat(vo.getAuthorId()).isEqualTo("9");
        assertThat(vo.getModuleId()).isEqualTo("7");
        assertThat(vo.getName()).isEqualTo("客户画像");
        assertThat(vo.getVersion()).isEqualTo("1.0.3");
        assertThat(vo.getCreatedAt()).isEqualTo(LocalDateTime.of(2026, 1, 1, 10, 0, 0));
        // 模块名与环境指针由 service 回填
        assertThat(vo.getModuleName()).isNull();
        assertThat(vo.getEnvs()).isNull();
    }

    @Test
    void metaVOLeavesNullIdsNull() {
        PgPage page = new PgPage();
        page.setId(101L);

        PageMetaVO vo = converter.toMetaVO(page);

        assertThat(vo.getAuthorId()).isNull();
        assertThat(vo.getModuleId()).isNull();
    }

    @Test
    void envPointerMapsAllFields() {
        PgPageEnv pointer = new PgPageEnv();
        pointer.setPageId(100L);
        pointer.setEnv("prod");
        pointer.setVersion("1.0.3");
        pointer.setOperatorId(9L);
        pointer.setOperator("张三");
        pointer.setDeployedAt(LocalDateTime.of(2026, 1, 2, 8, 30, 0));

        PageEnvVO vo = converter.toEnvVO(pointer);

        assertThat(vo.getPageId()).isEqualTo("100");
        assertThat(vo.getEnv()).isEqualTo("prod");
        assertThat(vo.getVersion()).isEqualTo("1.0.3");
        assertThat(vo.getOperatorId()).isEqualTo("9");
        assertThat(vo.getDeployedAt()).isEqualTo(LocalDateTime.of(2026, 1, 2, 8, 30, 0));
    }

    @Test
    void versionVOLeavesEnvsToService() {
        PgPageVersion version = new PgPageVersion();
        version.setId(200L);
        version.setPageId(100L);
        version.setVersion("1.0.2");
        version.setOperatorId(9L);
        version.setOperator("张三");
        version.setRemark("修复样式");

        PageVersionVO vo = converter.toVersionVO(version);

        assertThat(vo.getId()).isEqualTo("200");
        assertThat(vo.getPageId()).isEqualTo("100");
        assertThat(vo.getVersion()).isEqualTo("1.0.2");
        assertThat(vo.getOperatorId()).isEqualTo("9");
        assertThat(vo.getRemark()).isEqualTo("修复样式");
        assertThat(vo.getEnvs()).isNull();
    }
}
