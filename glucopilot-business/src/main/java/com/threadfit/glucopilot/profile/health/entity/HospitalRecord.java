package com.threadfit.glucopilot.profile.health.entity;

import lombok.Data;
import java.time.LocalDate;

@Data
public class HospitalRecord {
    private Long id;
    private Long userId;
    private Long mediaId;
    private String title;
    private String hospital;
    private String doctorName;
    private LocalDate visitDate;
    private String recordText;
    private String clientRequestId;
}
