package com.free.page.service;

import com.free.common.exception.BusinessException;
import com.free.page.client.knowledge.KnowledgeIndexClient;
import com.free.page.client.quality.QualitySampleClient;
import com.free.page.client.system.AuditClient;
import com.free.page.client.system.UserNameClient;
import com.free.page.client.system.UserRoleClient;
import com.free.page.convert.PageConverter;
import com.free.page.mapper.PgModuleMapper;
import com.free.page.mapper.PgPageEnvMapper;
import com.free.page.mapper.PgPageMapper;
import com.free.page.mapper.PgPageVersionMapper;
import com.free.page.mapper.PgTemplateMapper;
import com.free.page.model.dto.PageCreateDTO;
import com.free.page.model.entity.PgModule;
import com.free.page.model.entity.PgPage;
import com.free.page.model.vo.PageMetaVO;
import com.free.page.repository.PageSchemaRepository;
import com.free.page.repository.PageSchemaVersionRepository;
import com.free.page.repository.TemplateSchemaRepository;
import com.free.page.service.impl.PageServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 新建页面必须归属模块（POST /api/pages/create）：service 校验模块存在并写入 moduleId。
 */
@ExtendWith(MockitoExtension.class)
class PageCreateModuleTest {

    @Mock private PgPageMapper pageMapper;
    @Mock private PgPageVersionMapper pageVersionMapper;
    @Mock private PgPageEnvMapper pageEnvMapper;
    @Mock private PgModuleMapper moduleMapper;
    @Mock private PgTemplateMapper templateMapper;
    @Mock private PageSchemaRepository schemaRepository;
    @Mock private PageSchemaVersionRepository schemaVersionRepository;
    @Mock private TemplateSchemaRepository templateSchemaRepository;
    @Mock private MongoTemplate mongoTemplate;
    @Mock private UserNameClient userNameClient;
    @Mock private KnowledgeIndexClient knowledgeIndexClient;
    @Mock private QualitySampleClient qualitySampleClient;
    @Mock private PageConverter pageConverter;
    @Mock private PageAclService pageAclService;
    @Mock private UserRoleClient userRoleClient;
    @Mock private AuditClient auditClient;
    @Mock private PageVersionQueryService pageVersionQueryService;

    @InjectMocks private PageServiceImpl pageService;

    @BeforeEach
    void setUp() {
        lenient().when(pageMapper.insert(any(PgPage.class))).thenAnswer(inv -> {
            PgPage page = inv.getArgument(0);
            page.setId(100L);
            return 1;
        });
        lenient().when(pageConverter.toMetaVO(any())).thenAnswer(inv -> {
            PgPage page = inv.getArgument(0);
            return PageMetaVO.builder()
                    .id(String.valueOf(page.getId()))
                    .name(page.getName())
                    .moduleId(page.getModuleId() != null ? String.valueOf(page.getModuleId()) : null)
                    .build();
        });
    }

    @Test
    void createStoresModuleIdAndSchemaModule() {
        PgModule module = new PgModule();
        module.setId(10L);
        when(moduleMapper.selectById(10L)).thenReturn(module);
        PageCreateDTO dto = new PageCreateDTO();
        dto.setName("新页面");
        dto.setModuleId(10L);

        PageMetaVO vo = pageService.create(dto, 9L, "tester");

        org.mockito.ArgumentCaptor<com.free.page.model.document.PageSchemaDoc> captor =
                org.mockito.ArgumentCaptor.forClass(
                        com.free.page.model.document.PageSchemaDoc.class);
        verify(schemaRepository).save(captor.capture());
        org.assertj.core.api.Assertions.assertThat(captor.getValue().getModuleId()).isEqualTo("10");
        org.assertj.core.api.Assertions.assertThat(vo.getModuleId()).isEqualTo("10");
    }

    @Test
    void createRejectsUnknownModule() {
        when(moduleMapper.selectById(404L)).thenReturn(null);
        PageCreateDTO dto = new PageCreateDTO();
        dto.setName("新页面");
        dto.setModuleId(404L);

        assertThatThrownBy(() -> pageService.create(dto, 9L, "tester"))
                .isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(1001);
    }
}
