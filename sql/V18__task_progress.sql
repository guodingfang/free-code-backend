-- V18: task progress and cooperative cancellation
-- 列注释写在这里，全新数据卷建表即有；已有数据卷由 V24__fix_table_comments.sql 补齐。
ALTER TABLE `rq_task`
  ADD COLUMN `progress` INT NOT NULL DEFAULT 0
      COMMENT '进度百分比 0–100（逐条上报，不是心跳）',
  ADD COLUMN `stage` VARCHAR(64) DEFAULT NULL
      COMMENT '当前阶段描述（如「识别第 3/8 页」）',
  ADD COLUMN `cancel_requested` TINYINT NOT NULL DEFAULT 0
      COMMENT '取消标记：1 表示请求取消，handler 在检查点自行退出';
