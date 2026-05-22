package com.lin.aiagent.orchestration.model;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
public class TaskPlan {

    private TaskType taskType = TaskType.UNKNOWN;
    private List<String> steps = new ArrayList<>();
    private boolean needSearch;
    private boolean needImages;
    private boolean needPdf;
    private boolean needMcp;
}
