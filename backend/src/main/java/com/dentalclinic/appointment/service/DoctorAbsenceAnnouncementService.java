package com.dentalclinic.appointment.service;

import com.dentalclinic.appointment.dto.DoctorAbsenceRequest;
import com.dentalclinic.appointment.dto.DoctorAbsenceAnnouncementResponse;
import com.dentalclinic.appointment.dto.DoctorAbsenceAnnouncementResponse.AffectedAppointment;
import com.dentalclinic.appointment.entity.Appointment;
import com.dentalclinic.appointment.entity.AppointmentStatus;
import com.dentalclinic.appointment.repository.AppointmentRepository;
import com.dentalclinic.common.constant.ErrorCode;
import com.dentalclinic.common.exception.BusinessException;
import com.dentalclinic.common.exception.ConflictException;
import com.dentalclinic.common.util.ClinicTimeProvider;
import com.dentalclinic.notification.service.NotificationService;
import com.dentalclinic.schedule.entity.ScheduleSession;
import com.dentalclinic.schedule.service.DoctorAbsenceService;
import com.dentalclinic.schedule.service.DoctorScheduleService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class DoctorAbsenceAnnouncementService {
    private final AppointmentRepository appointmentRepository;
    private final DoctorAbsenceService absenceService;
    private final DoctorScheduleService scheduleService;
    private final NotificationService notificationService;
    private final ClinicTimeProvider timeProvider;

    @Transactional
    public DoctorAbsenceAnnouncementResponse preview(DoctorAbsenceRequest request) {
        return process(request, null);
    }

    @Transactional
    public DoctorAbsenceAnnouncementResponse announce(UUID adminId, DoctorAbsenceRequest request) {
        return process(request, adminId);
    }

    private DoctorAbsenceAnnouncementResponse process(DoctorAbsenceRequest request, UUID adminId) {
        if (request.absenceDate().isBefore(timeProvider.today())) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "Không thể báo vắng cho ngày đã qua");
        }
        // Booking, rescheduling and walk-in use the same doctor lock before checking availability.
        String doctorName = scheduleService.lockDoctorForAbsence(request.doctorId());
        if (absenceService.find(request.doctorId(), request.absenceDate(), request.absenceDate()).stream()
                .anyMatch(a -> request.sessions().contains(a.session()))) {
            throw new ConflictException("Bác sĩ đã được báo vắng trong ngày/buổi đã chọn");
        }
        List<Appointment> affected = appointmentRepository
                .findAllByDoctorService_Doctor_IdAndAppointmentDateAndSessionInAndStatusIn(
                        request.doctorId(), request.absenceDate(), request.sessions(),
                        List.of(AppointmentStatus.BOOKED, AppointmentStatus.CHECKED_IN))
                .stream().sorted(Comparator.comparing(Appointment::getSession)
                        .thenComparing(Appointment::getQueueNumber).thenComparing(Appointment::getId)).toList();
        String reason = request.reason().trim().replaceAll("\\s+", " ");
        String period = request.sessions().size() == 2 ? "trong ngày "
                : request.sessions().contains(ScheduleSession.MORNING) ? "vào buổi sáng ngày " : "vào buổi chiều ngày ";
        String content = "Bác sĩ " + doctorName + " không thể thực hiện lịch khám " + period
                + request.absenceDate().format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
                + " vì " + reason + ". Phòng khám chân thành xin lỗi bạn vì sự bất tiện này.";
        if (adminId != null) {
            Map<ScheduleSession, UUID> absenceIds = new EnumMap<>(ScheduleSession.class);
            request.sessions().stream().sorted().forEach(session -> absenceIds.put(session,
                    absenceService.create(request.doctorId(), request.absenceDate(), session, reason, adminId).id()));
            for (Appointment appointment : affected) {
                if (appointment.getPatient().getUser() != null) {
                    notificationService.create(appointment.getPatient().getUser().getId(), appointment.getId(),
                            absenceIds.get(appointment.getSession()), content);
                }
            }
        }
        long recipients = affected.stream().filter(a -> a.getPatient().getUser() != null)
                .map(a -> a.getPatient().getUser().getId()).distinct().count();
        long notifications = affected.stream().filter(a -> a.getPatient().getUser() != null).count();
        return new DoctorAbsenceAnnouncementResponse(request.doctorId(), doctorName, request.absenceDate(),
                request.sessions(), reason, content, affected.stream().map(a -> new AffectedAppointment(
                        a.getId(), a.getPatient().getFullName(), a.getSession(), a.getQueueNumber(),
                        a.getPatient().getUser() != null)).toList(), recipients, notifications);
    }
}
