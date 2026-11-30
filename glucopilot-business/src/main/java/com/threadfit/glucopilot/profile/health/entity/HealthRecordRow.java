package com.threadfit.glucopilot.profile.health.entity;

import lombok.Data;
import java.time.LocalDateTime;

/** 两种来源在数据库合并后的列表行；不包含问诊单正文。 */
@Data
public class HealthRecordRow {
    private String id;
    private String source;
    private String title;
    private LocalDateTime occurredAt;
    private String hospital;
    private String doctorName;
    private String status;
    private String preview;
}
