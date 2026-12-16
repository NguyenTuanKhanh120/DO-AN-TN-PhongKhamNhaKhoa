package com.dentalclinic.schedule.repository;

import com.dentalclinic.schedule.entity.DoctorAbsence;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public interface DoctorAbsenceRepository extends JpaRepository<DoctorAbsence, UUID> {
    List<DoctorAbsence> findAllByDoctorIdAndAbsenceDateBetween(UUID doctorId, LocalDate fromDate, LocalDate toDate);
}
