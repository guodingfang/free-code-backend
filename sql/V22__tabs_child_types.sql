-- Tabs 的合法子组件：Tab -> TabPanelPage
--
-- 背景：`pg_component` 里 Tabs.child_types 原本是 ["Tab"]，但库里**没有 code='Tab' 的组件**
-- （只有 Tabs / TabPanelPage / TablePro）。于是：
--   1) 校验器为了不误报，专门把 `Tab` 从「未知组件」里豁免掉，掩盖了这个不一致；
--   2) 模型按契约输出 Tabs > Tab > TabPanelPage，编辑器不认识 Tab 这一层，
--      标签页区域渲染成空白 —— 实测同一份 schema 只删掉 Tab 层，canvas 从 0 变 2，三次复现。
--
-- 正确结构是两层：Tabs > TabPanelPage，页签标题取面板的 config.props.title。
--
-- 幂等：重复执行结果一致。全新数据卷由 `V1__init_page.sql` 之后的任意时点执行均可。

-- 用库名前缀，脚本无需 USE（docker exec 传入时没有默认库）
UPDATE free_page.pg_component
SET child_types = '["TabPanelPage"]'
WHERE code = 'Tabs'
  AND deleted = 0
  AND child_types <> '["TabPanelPage"]';
