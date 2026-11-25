"""评测迁移交叉验证的比对器。

证明「判定从 Node 搬到 Java」没有改变任何结论。输入三类文件：

1. ``free-eval/target/crosscheck-java.json``  —— Java 抽出的事实快照
2. ``<js-facts>``                            —— JS 按历史脚本口径抽出的事实快照
3. ``free-eval/target/crosscheck-checks.json`` —— Java 的逐条判定结果
4. ``<recorded-run>``                        —— 一次真实评测的结果（含 JS 的 checks）

用法::

    python scripts/crosscheck-eval-migration-compare.py <js-facts> <recorded-run>

退出码 1 表示存在不一致（可直接用于 CI 门禁）。
"""

import json
import sys

# 运行时事实：不来自 schema，Java 侧在这一步不产出，比对时排除
RUNTIME_CHECKS = {
    'sse', 'parseOk', 'schema', 'validated', 'errors', 'warnings', 'truncated',
    'applySmoke', 'applySmoke:skipped', 'metrics',
}


def load(path):
    with open(path, encoding='utf-8') as handle:
        return json.load(handle)


def compare_facts(java_rows, js_rows):
    """事实层：同一份 schema 抽出的 15 个字段必须逐一对齐。"""
    problems = []
    java_map = {row['caseId']: row for row in java_rows}
    js_map = {row['caseId']: row for row in js_rows}

    only_java = sorted(set(java_map) - set(js_map))
    only_js = sorted(set(js_map) - set(java_map))
    if only_java:
        problems.append(f'只有 Java 有这些 schema: {only_java}')
    if only_js:
        problems.append(f'只有 JS 有这些 schema: {only_js}')

    for case_id in sorted(set(java_map) & set(js_map)):
        for key, js_value in js_map[case_id].items():
            if key == 'caseId':
                continue
            java_value = java_map[case_id].get(key)
            if isinstance(js_value, list):
                # 集合口径：seriesTypes 的重复次数不影响任何断言
                if set(map(str, java_value or [])) != set(map(str, js_value)):
                    problems.append(
                        f'事实 {case_id}.{key}: Java={java_value} JS={js_value}')
            elif java_value != js_value:
                problems.append(
                    f'事实 {case_id}.{key}: Java={java_value} JS={js_value}')
    return problems, len(java_map)


def compare_checks(java_rows, recorded):
    """判定层：每条结构类检查项的 true/false 必须一致。"""
    problems = []
    java_map = {row['caseId']: row['checks'] for row in java_rows}
    compared = 0

    for row in recorded.get('results', []):
        case_id = row['id']
        if case_id not in java_map:
            continue
        js_checks = {
            check['name']: check['ok']
            for check in (row.get('checks') or [])
            if check['name'] not in RUNTIME_CHECKS
        }
        mine = java_map[case_id]
        for name, ok in js_checks.items():
            compared += 1
            if name not in mine:
                problems.append(f'判定 {case_id}.{name}: 只有 JS（{ok}）')
            elif mine[name] != ok:
                problems.append(f'判定 {case_id}.{name}: Java={mine[name]} JS={ok}')
        for name, ok in mine.items():
            if name not in js_checks:
                problems.append(f'判定 {case_id}.{name}: 只有 Java（{ok}）')
    return problems, compared


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    js_facts_path, recorded_path = sys.argv[1], sys.argv[2]

    java_facts = load('free-eval/target/crosscheck-java.json')
    java_checks = load('free-eval/target/crosscheck-checks.json')
    js_facts = load(js_facts_path)
    recorded = load(recorded_path)

    fact_problems, fact_cases = compare_facts(java_facts, js_facts)
    check_problems, checked = compare_checks(java_checks, recorded)
    problems = fact_problems + check_problems

    print(f'比对：事实 {fact_cases} 份 schema、判定 {checked} 个检查项')
    if problems:
        print(f'✗ {len(problems)} 处不一致：')
        for item in problems:
            print('   ' + item)
        return 1
    print('✓ 事实与判定完全一致：迁移没有改变任何结论')
    return 0


if __name__ == '__main__':
    sys.exit(main())
