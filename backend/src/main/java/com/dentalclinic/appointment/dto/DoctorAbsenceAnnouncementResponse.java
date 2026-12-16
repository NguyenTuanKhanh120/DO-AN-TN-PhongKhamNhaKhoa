package com.dentalclinic.appointment.dto;

import com.dentalclinic.schedule.entity.ScheduleSession;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public record DoctorAbsenceAnnouncementResponse(
        UUID doctorId, String doctorName, LocalDate absenceDate, Set<ScheduleSession> sessions,
        String reason, String content, List<AffectedAppointment> appointments, long recipientCount,
        long notificationCount
) {
    public record AffectedAppointment(UUID id, String patientName, ScheduleSession session,
                                      int queueNumber, boolean hasAccount) {}
}
