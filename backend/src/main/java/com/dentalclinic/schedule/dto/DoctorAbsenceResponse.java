package com.dentalclinic.schedule.dto;

import com.dentalclinic.schedule.entity.ScheduleSession;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record DoctorAbsenceResponse(UUID id, UUID doctorId, LocalDate absenceDate,
                                    ScheduleSession session, String reason, UUID createdBy, Instant createdAt) {}
