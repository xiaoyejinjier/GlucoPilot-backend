package com.threadfit.glucopilot.profile.health.dto;

import jakarta.validation.constraints.*;
import java.time.LocalDate;

public final class HealthRecordDtos {
    private HealthRecordDtos() {}

    public record Recognize(@NotNull @Positive Long mediaId) {}

    public record Save(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,64}") String clientRequestId,
            @NotNull @Positive Long mediaId,
            @NotBlank @Size(max = 80) String title,
            @Size(max = 120) String hospital,
            @Size(max = 50) String doctorName,
            @NotNull LocalDate visitDate,
            @NotBlank @Size(max = 12000) String recordText) {}

    public record Draft(
            String mediaId, String title, String hospital, String doctorName,
            LocalDate visitDate, String recordText, String notice) {}

    public record Detail(
            String id, String title, String hospital, String doctorName,
            LocalDate visitDate, String recordText, String mediaId, String imagePath) {}
}
