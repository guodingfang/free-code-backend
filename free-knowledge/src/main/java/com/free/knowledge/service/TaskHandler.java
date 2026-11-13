package com.free.knowledge.service;

import com.free.knowledge.model.entity.RqTask;

/**
 * 单类任务执行器。
 */
public interface TaskHandler {

    String taskType();

    void execute(RqTask task) throws Exception;
}
