package com.dentalclinic.appointment.dto;

import com.dentalclinic.schedule.entity.ScheduleSession;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

public record DoctorAbsenceRequest(
        @NotNull UUID doctorId,
        @NotNull LocalDate absenceDate,
        @NotEmpty @Size(max = 2) Set<@NotNull ScheduleSession> sessions,
        @NotBlank @Size(max = 1000) String reason
) {}
