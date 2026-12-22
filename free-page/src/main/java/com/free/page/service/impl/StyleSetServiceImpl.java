package com.free.page.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.free.common.constant.ResultCode;
import com.free.common.exception.BusinessException;
import com.free.page.mapper.PgModuleMapper;
import com.free.page.mapper.PgStyleSetMapper;
import com.free.page.model.dto.StyleSetCreateDTO;
import com.free.page.model.dto.StyleSetUpdateDTO;
import com.free.page.model.entity.PgModule;
import com.free.page.model.entity.PgStyleSet;
import com.free.page.service.StyleSetService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class StyleSetServiceImpl implements StyleSetService {

    private static final int MAX_CODE_LENGTH = 50;
    private static final int MAX_NAME_LENGTH = 100;
    private static final int MAX_DESCRIPTION_LENGTH = 255;
    /** 编码字符集：与前端样式集编辑器保持一致，避免出现 URL / 脚本难以处理的字符 */
    private static final String CODE_PATTERN = "^[A-Za-z0-9][A-Za-z0-9._-]*$";
    private static final String MODE_KEY = "__mode";

    private final PgStyleSetMapper mapper;
    /** 删除样式集时清理模块的 styleSetIds 引用 */
    private final PgModuleMapper moduleMapper;

    @Override
    public List<PgStyleSet> list() {
        return mapper.selectList(
                new LambdaQueryWrapper<PgStyleSet>().orderByAsc(PgStyleSet::getId)
        );
    }

    @Override
    public List<PgStyleSet> listByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return new ArrayList<>();
        }
        List<Long> queryIds = ids.stream()
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        if (queryIds.isEmpty()) {
            return new ArrayList<>();
        }
        Map<Long, PgStyleSet> byId = new HashMap<>();
        for (PgStyleSet styleSet : mapper.selectBatchIds(queryIds)) {
            byId.put(styleSet.getId(), styleSet);
        }
        // 顺序与重复项都沿用 module.styleSetIds，不排序、不去重
        List<PgStyleSet> result = new ArrayList<>(ids.size());
        for (Long id : ids) {
            PgStyleSet styleSet = id != null ? byId.get(id) : null;
            if (styleSet != null) {
                result.add(styleSet);
            }
        }
        return result;
    }

    @Override
    @Transactional
    public PgStyleSet create(StyleSetCreateDTO dto) {
        PgStyleSet entity = new PgStyleSet();
        entity.setCode(validateNewCode(dto.getCode()));
        entity.setName(validateName(dto.getName()));
        entity.setDescription(validateDescription(dto.getDescription()));
        entity.setStatus(validateStatus(dto.getStatus()));
        entity.setTokens(validateTokens(dto.getTokens()));
        ensureCodeAvailable(entity.getCode(), null);
        try {
            mapper.insert(entity);
        } catch (DuplicateKeyException e) {
            // uk_code 覆盖软删除行：带已删除编码时前置查询会漏掉，这里兜底成可读业务码
            throw new BusinessException(ResultCode.ALREADY_EXISTS,
                    "样式集编码已存在: " + entity.getCode());
        }
        return entity;
    }

    @Override
    public PgStyleSet getById(Long id) {
        PgStyleSet entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "样式集不存在");
        return entity;
    }

    @Override
    @Transactional
    public PgStyleSet update(StyleSetUpdateDTO dto) {
        PgStyleSet entity = mapper.selectById(dto.getId());
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "样式集不存在");
        // 部分更新：只覆盖请求体中显式传入的字段，避免把未传字段置空。
        // code 创建后不可修改；请求里原样带回当前 code 是允许的（前端编辑态会禁用输入框）。
        if (dto.getCode() != null) {
            String code = dto.getCode().trim();
            if (!StringUtils.hasText(code)) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "样式集编码不能为空");
            }
            if (!code.equals(entity.getCode())) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "样式集编码创建后不可修改: " + entity.getCode());
            }
        }
        if (dto.getName() != null) entity.setName(validateName(dto.getName()));
        if (dto.getDescription() != null) entity.setDescription(validateDescription(dto.getDescription()));
        if (dto.getStatus() != null) entity.setStatus(validateStatus(dto.getStatus()));
        if (dto.getTokens() != null) entity.setTokens(validateTokens(dto.getTokens()));
        try {
            mapper.updateById(entity);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS,
                    "样式集编码已存在: " + entity.getCode());
        }
        return entity;
    }

    @Override
    @Transactional
    public void delete(Long id) {
        PgStyleSet entity = mapper.selectById(id);
        if (entity == null) throw new BusinessException(ResultCode.NOT_FOUND, "样式集不存在");
        mapper.deleteById(id);
        // 清理模块引用：styles 是全局表，模块通过 JSON 数组 styleSetIds 引用；
        // 不清理会留下指向已删除样式集的悬空 id（前端会跳过，但数据不再自洽）。
        for (PgModule module : moduleMapper.selectList(new LambdaQueryWrapper<PgModule>())) {
            List<Long> ids = module.getStyleSetIds();
            if (ids == null || !ids.contains(id)) {
                continue;
            }
            List<Long> remaining = ids.stream().filter(styleSetId -> !id.equals(styleSetId))
                    .collect(Collectors.toList());
            module.setStyleSetIds(remaining);
            moduleMapper.updateById(module);
        }
    }

    // ------------------------------------------------------------------ 校验

    private String validateNewCode(String raw) {
        String code = raw == null ? "" : raw.trim();
        if (!StringUtils.hasText(code)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "样式集编码不能为空");
        }
        if (code.length() > MAX_CODE_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "样式集编码不能超过 " + MAX_CODE_LENGTH + " 个字符");
        }
        if (!code.matches(CODE_PATTERN)) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "样式集编码只能包含字母、数字、点、下划线和连字符，且需以字母或数字开头");
        }
        return code;
    }

    private String validateName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (!StringUtils.hasText(name)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "样式集名称不能为空");
        }
        if (name.length() > MAX_NAME_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "样式集名称不能超过 " + MAX_NAME_LENGTH + " 个字符");
        }
        return name;
    }

    private String validateDescription(String raw) {
        if (raw == null) {
            return null;
        }
        String description = raw.trim();
        if (description.length() > MAX_DESCRIPTION_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "样式集描述不能超过 " + MAX_DESCRIPTION_LENGTH + " 个字符");
        }
        return description;
    }

    private Integer validateStatus(Integer status) {
        if (status == null) {
            return 1;
        }
        if (status != 0 && status != 1) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "样式集状态只能是 0（停用）或 1（启用）");
        }
        return status;
    }

    /**
     * Token 校验：只校验形状，不做 key 白名单、也不校验具体 CSS 值格式。
     * <p>
     * 前端 Token 会持续扩展（2026-12 从 128 个扩到 152 个），后端写死白名单会让新 Token 被静默丢弃；
     * 值允许 {@code var(--x)} / {@code color-mix(...)} / {@code rgba()} / {@code #hex} 等完整 CSS 值。
     * 保留键 {@code __mode} 原样保留。
     */
    private Map<String, Object> validateTokens(Map<String, Object> tokens) {
        if (tokens == null) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : tokens.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "tokens 的键不能为空");
            }
            boolean modeKey = MODE_KEY.equals(key);
            boolean tokenKey = key.startsWith("--") && key.length() > 2
                    && key.chars().noneMatch(Character::isWhitespace);
            if (!modeKey && !tokenKey) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "非法的 token key（必须以 -- 开头或为 __mode）: " + key);
            }
            Object value = entry.getValue();
            if (!(value instanceof String)) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "token 的值必须是字符串: " + key);
            }
            result.put(key, value);
        }
        return result;
    }

    private void ensureCodeAvailable(String code, Long excludeId) {
        long count = mapper.selectCount(new LambdaQueryWrapper<PgStyleSet>()
                .eq(PgStyleSet::getCode, code)
                .ne(excludeId != null, PgStyleSet::getId, excludeId));
        if (count > 0) {
            throw new BusinessException(ResultCode.ALREADY_EXISTS, "样式集编码已存在: " + code);
        }
    }
}
