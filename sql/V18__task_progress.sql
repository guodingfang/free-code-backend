-- V18: task progress and cooperative cancellation
ALTER TABLE `rq_task`
  ADD COLUMN `progress` INT NOT NULL DEFAULT 0,
  ADD COLUMN `stage` VARCHAR(64) DEFAULT NULL,
  ADD COLUMN `cancel_requested` TINYINT NOT NULL DEFAULT 0;
