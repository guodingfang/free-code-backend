package com.free.page.controller;

import com.free.common.core.R;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/**
 * 演示接口（白名单，免鉴权）
 * 返回编辑器默认 mock 页 schema
 */
@RestController
@RequestMapping("/api/demo")
public class DemoController {

    @GetMapping
    public R<Map<String, Object>> demo() {
        Map<String, Object> schema = new HashMap<>();
        schema.put("pageId", "demo");
        schema.put("pageName", "演示页面");
        schema.put("config", new HashMap<>());
        schema.put("events", new ArrayList<>());
        schema.put("apis", new HashMap<>());
        schema.put("variables", new ArrayList<>());
        schema.put("elements", new ArrayList<>());
        schema.put("elementsMap", new HashMap<>());
        schema.put("version", 1);
        return R.ok(schema);
    }
}
