package com.free.knowledge.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.free.common.constant.ResultCode;
import com.free.common.core.PageResult;
import com.free.common.exception.BusinessException;
import com.free.knowledge.client.page.ComponentSourceClient;
import com.free.knowledge.convert.ComponentCapabilityConverter;
import com.free.knowledge.mapper.RqComponentCapabilityMapper;
import com.free.knowledge.model.dto.ComponentCapabilityListDTO;
import com.free.knowledge.model.entity.ComponentContract;
import com.free.knowledge.model.entity.RqComponentCapability;
import com.free.knowledge.model.vo.ComponentCapabilityVO;
import com.free.knowledge.model.vo.ComponentSyncResultVO;
import com.free.knowledge.service.ComponentCapabilityService;
import com.free.knowledge.service.support.ComponentContractDeriver;
import com.free.knowledge.service.support.ComponentSemantics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class ComponentCapabilityServiceImpl implements ComponentCapabilityService {

    private static final String SCHEMA_SOURCE_DERIVED = "derived";
    /** 人工或前端 registry 写入的契约，sync 不得覆盖 */
    private static final Set<String> CONTRACT_OWNED_SOURCES = Set.of("registry", "manual");
    private static final BigDecimal DERIVED_CONFIDENCE = new BigDecimal("0.3000");

    private final RqComponentCapabilityMapper mapper;
    private final ComponentSourceClient componentSourceClient;
    private final ComponentContractDeriver contractDeriver;
    private final ComponentCapabilityConverter componentCapabilityConverter;
    private final ComponentSemantics componentSemantics;

    @Override
    public PageResult<ComponentCapabilityVO> list(ComponentCapabilityListDTO dto) {
        int pageNo = dto.getPage() != null && dto.getPage() > 0 ? dto.getPage() : 1;
        int pageSize = dto.getPageSize() != null ? Math.min(Math.max(dto.getPageSize(), 1), 200) : 20;
        String keyword = dto.getKeyword() == null ? null : dto.getKeyword().trim();

        LambdaQueryWrapper<RqComponentCapability> wrapper = new LambdaQueryWrapper<RqComponentCapability>()
                .eq(dto.getSource() != null && !dto.getSource().isBlank(),
                        RqComponentCapability::getSource, dto.getSource())
                .eq(dto.getGroupName() != null && !dto.getGroupName().isBlank(),
                        RqComponentCapability::getGroupName, dto.getGroupName())
                .and(keyword != null && !keyword.isEmpty(), w -> w
                        .like(RqComponentCapability::getType, keyword)
                        .or()
                        .like(RqComponentCapability::getName, keyword)
                        .or()
                        .like(RqComponentCapability::getSemanticDesc, keyword))
                .orderByAsc(RqComponentCapability::getGroupName)
                .orderByAsc(RqComponentCapability::getType);

        Page<RqComponentCapability> result = mapper.selectPage(new Page<>(pageNo, pageSize), wrapper);
        // 列表不回契约明细，避免整页响应被 propsSchema 撑大；需要契约请调 detail
        return PageResult.of(result.getRecords().stream()
                .map(componentCapabilityConverter::toSummaryVO)
                .toList(), result.getTotal());
    }

    @Override
    public ComponentCapabilityVO detail(String type) {
        if (type == null || type.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "type 不能为空");
        }
        RqComponentCapability capability = mapper.selectOne(
                new LambdaQueryWrapper<RqComponentCapability>()
                        .eq(RqComponentCapability::getType, type.trim()));
        if (capability == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "组件能力不存在: " + type);
        }
        return componentCapabilityConverter.toVO(capability);
    }

    @Override
    public ComponentSyncResultVO sync() {
        List<ComponentSourceClient.SourceComponent> components = componentSourceClient.fetchEnabled();
        if (components.isEmpty()) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "未从 free-page 同步到任何组件，请确认 free-page 已启动且组件已发布");
        }

        Map<String, RqComponentCapability> existing = new HashMap<>();
        mapper.selectList(new LambdaQueryWrapper<RqComponentCapability>())
                .forEach(item -> existing.put(item.getType(), item));

        // 描述符缺失保护：system/business 组件本应带 schema。整批都没有，通常是 free-page
        // 版本不支持 includeSchema；单个缺失可能是实例版本不一致或描述符被删。
        // 两种情况都保留已有契约，只刷新元数据，避免滚动升级期间把契约清空。
        long schemaCapable = components.stream().filter(item -> isSchemaCapable(item.source())).count();
        long withDescriptor = components.stream()
                .filter(item -> isSchemaCapable(item.source()))
                .filter(item -> item.schema() != null)
                .count();
        if (schemaCapable > 0 && withDescriptor == 0) {
            log.warn("free-page 列表未返回任何组件描述符（schemaCapable={}），"
                    + "本次只刷新元数据；请确认 free-page 已升级到支持 includeSchema 的版本",
                    schemaCapable);
        }

        LocalDateTime now = LocalDateTime.now();
        int created = 0;
        int updated = 0;
        int skipped = 0;
        int withContract = 0;
        for (ComponentSourceClient.SourceComponent source : components) {
            String type = source.code() == null ? null : source.code().trim();
            if (type == null || type.isEmpty() || type.length() > 64) {
                skipped++;
                continue;
            }
            RqComponentCapability capability = existing.get(type);
            boolean creating = capability == null;
            if (creating) {
                capability = new RqComponentCapability();
                capability.setType(type);
            }
            // registry / manual 的契约由人工维护，sync 只刷新元数据，不覆盖
            boolean keepContract = !creating
                    && CONTRACT_OWNED_SOURCES.contains(capability.getSchemaSource());
            // system/business 却没拿到描述符：无法判断是实例版本旧还是描述符被删，
            // 保守起见保留已有契约，不用 null 覆盖
            boolean descriptorMissing = isSchemaCapable(source.source()) && source.schema() == null;
            fillFromSource(capability, source, now);

            boolean cleared = false;
            if (keepContract || descriptorMissing) {
                if (capability.getContract() != null) {
                    withContract++;
                }
            } else {
                // 描述符与契约同源，一次派生、整体替换；composite 没有描述符时契约为 null
                ComponentContract contract = contractDeriver.derive(source.schema());
                cleared = capability.getContract() != null && contract == null;
                capability.setContract(contract);
                capability.setSchemaSource(contract == null ? null : SCHEMA_SOURCE_DERIVED);
                capability.setConfidence(contract == null ? null : DERIVED_CONFIDENCE);
                if (contract != null) {
                    withContract++;
                }
            }

            if (creating) {
                mapper.insert(capability);
                created++;
            } else if (cleared) {
                // updateById 会忽略 null 字段，清空契约必须显式 set
                mapper.update(capability, Wrappers.<RqComponentCapability>lambdaUpdate()
                        .eq(RqComponentCapability::getId, capability.getId())
                        .set(RqComponentCapability::getContract, null)
                        .set(RqComponentCapability::getSchemaSource, null)
                        .set(RqComponentCapability::getConfidence, null));
                updated++;
            } else {
                mapper.updateById(capability);
                updated++;
            }
        }

        log.info("组件能力同步完成: fetched={}, created={}, updated={}, skipped={}, withContract={}",
                components.size(), created, updated, skipped, withContract);

        ComponentSyncResultVO vo = new ComponentSyncResultVO();
        vo.setFetched(components.size());
        vo.setCreated(created);
        vo.setUpdated(updated);
        vo.setSkipped(skipped);
        vo.setWithContract(withContract);
        vo.setSyncedAt(now);
        return vo;
    }

    private boolean isSchemaCapable(String source) {
        return "system".equalsIgnoreCase(source) || "business".equalsIgnoreCase(source);
    }

    private void fillFromSource(RqComponentCapability target,
                                ComponentSourceClient.SourceComponent source, LocalDateTime now) {
        target.setName(truncate(source.name(), 100));
        target.setGroupName(truncate(source.groupName(), 50));
        target.setSource(truncate(source.source(), 20));
        // 语义以仓库里的 component-semantics.json 为准：那里同时给了 semanticDesc 与 useWhen，
        // 而平台侧的 description 基本是空的（实测 55 个组件覆盖率 0），模型因此只知道类型名。
        ComponentSemantics.Entry semantics = componentSemantics.find(target.getType());
        if (semantics != null && semantics.semanticDesc() != null) {
            target.setSemanticDesc(truncate(semantics.semanticDesc(), 500));
            target.setUseWhen(truncate(semantics.useWhen(), 500));
        } else if (source.description() != null && !source.description().isBlank()) {
            // 没有人工语义时退回平台 description，至少不是空
            target.setSemanticDesc(source.description());
        }
        target.setChildTypes(source.childTypes() == null || source.childTypes().isEmpty()
                ? null : source.childTypes());
        updateSchemaVersion(target, source.version());
        target.setSyncedAt(now);
    }

    private void updateSchemaVersion(RqComponentCapability target, String version) {
        if (version != null && !version.isBlank()) {
            target.setSchemaVersion(version);
        } else if (target.getSchemaVersion() == null) {
            target.setSchemaVersion("1.0");
        }
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    @Override
    public Map<String, Object> stats() {
        Map<String, Object> result = new HashMap<>();
        try {
            // 一条 SQL 出全部计数：避免为了一个看板开 N 次查询
            QueryWrapper<RqComponentCapability> wrapper = new QueryWrapper<RqComponentCapability>()
                    .select("COUNT(*) AS total",
                            "AVG(confidence) AS avgConfidence",
                            "SUM(CASE WHEN use_when IS NOT NULL AND use_when <> '' THEN 1 ELSE 0 END)"
                                    + " AS withUseWhen",
                            "SUM(CASE WHEN semantic_desc IS NOT NULL AND semantic_desc <> '' THEN 1 ELSE 0 END)"
                                    + " AS withSemanticDesc");
            List<Map<String, Object>> rows = mapper.selectMaps(wrapper);
            Map<String, Object> row = rows == null || rows.isEmpty() ? Map.of() : rows.get(0);
            long total = number(row.get("total")).longValue();
            result.put("componentCount", total);
            result.put("avgConfidence", round(number(row.get("avgConfidence"))));
            result.put("withUseWhenCount", number(row.get("withUseWhen")).longValue());
            result.put("withSemanticDescCount", number(row.get("withSemanticDesc")).longValue());
            result.put("useWhenCoverage", total == 0 ? 0.0
                    : round((double) number(row.get("withUseWhen")).longValue() / total));
        } catch (RuntimeException e) {
            log.warn("组件知识统计失败: {}", e.getMessage());
            result.put("componentCount", 0);
            result.put("avgConfidence", 0.0);
            result.put("withUseWhenCount", 0);
            result.put("withSemanticDescCount", 0);
            result.put("useWhenCoverage", 0.0);
        }
        return result;
    }

    private static Number number(Object value) {
        return value instanceof Number num ? num : BigDecimal.ZERO;
    }

    private static double round(Number value) {
        return BigDecimal.valueOf(value.doubleValue())
                .setScale(4, java.math.RoundingMode.HALF_UP)
                .doubleValue();
    }
}
