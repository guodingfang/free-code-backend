package com.free.eval.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

/**
 * 交叉验证：导出真实 schema 的事实快照，供 JS 侧对照（**不参与常规测试断言**）。
 * <p>
 * 它总是不失败地跑完并写出文件，因为"一致不一致"这件事由外部的比对脚本来判定 ——
 * 在 Java 里写断言只能证明"Java 自己和自己一致"，证明不了"和 JS 一致"。
 * <p>
 * 目录从**环境变量** {@code EVAL_CROSSCHECK_DIR} 读，不用 -D：
 * PowerShell 会把 {@code -Deval.crosscheck.dir=C:\...} 拆成"插件前缀 + 参数"，
 * Maven 直接报 {@code No plugin found for prefix '.crosscheck.dir=C'}。
 * 目录不存在则跳过，不污染常规 CI。
 */
class CrossCheckDumpTest {

    @Test
    void dumpFactsForComparison() throws Exception {
        String dir = System.getenv("EVAL_CROSSCHECK_DIR");
        if (dir == null || dir.isBlank() || !Files.isDirectory(Paths.get(dir))) {
            System.out.println("[crosscheck] 未设置 EVAL_CROSSCHECK_DIR（或目录不存在），跳过导出");
            return;
        }
        Path source = Paths.get(dir);
        List<Map<String, Object>> rows = CrossCheckFixture.factsOf(source);
        Path out = Paths.get("target", "crosscheck-java.json");
        Files.createDirectories(out.getParent());
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(out.toFile(), rows);
        System.out.println("[crosscheck] 已导出 " + rows.size() + " 份事实快照到 " + out.toAbsolutePath());
    }
}
