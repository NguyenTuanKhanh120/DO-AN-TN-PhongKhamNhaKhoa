package com.dentalclinic.schedule.service;

import com.dentalclinic.common.exception.ConflictException;
import com.dentalclinic.common.util.ClinicTimeProvider;
import com.dentalclinic.schedule.dto.DoctorAbsenceResponse;
import com.dentalclinic.schedule.entity.DoctorAbsence;
import com.dentalclinic.schedule.entity.ScheduleSession;
import com.dentalclinic.schedule.repository.DoctorAbsenceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class DoctorAbsenceService {
    private final DoctorAbsenceRepository repository;
    private final ClinicTimeProvider timeProvider;

    @Transactional(readOnly = true)
    public List<DoctorAbsenceResponse> find(UUID doctorId, LocalDate from, LocalDate to) {
        return repository.findAllByDoctorIdAndAbsenceDateBetween(doctorId, from, to).stream()
                .map(a -> new DoctorAbsenceResponse(a.getId(), a.getDoctorId(), a.getAbsenceDate(),
                        a.getSession(), a.getReason(), a.getCreatedBy(), a.getCreatedAt())).toList();
    }

    @Transactional
    public DoctorAbsenceResponse create(UUID doctorId, LocalDate date, ScheduleSession session,
                                         String reason, UUID adminId) {
        if (find(doctorId, date, date).stream().anyMatch(a -> a.session() == session)) {
            throw new ConflictException("Bác sĩ đã được báo vắng trong ngày/buổi này");
        }
        DoctorAbsence absence = new DoctorAbsence();
        absence.setDoctorId(doctorId);
        absence.setAbsenceDate(date);
        absence.setSession(session);
        absence.setReason(reason);
        absence.setCreatedBy(adminId);
        absence.setCreatedAt(timeProvider.now());
        repository.saveAndFlush(absence);
        return new DoctorAbsenceResponse(absence.getId(), doctorId, date, session, reason, adminId, absence.getCreatedAt());
    }

    public static String warning(String doctorName, String reason) {
        return "Bác sĩ " + doctorName + " vắng buổi khám này vì " + reason
                + ". Phòng khám xin lỗi bạn vì sự bất tiện này.";
    }
}
