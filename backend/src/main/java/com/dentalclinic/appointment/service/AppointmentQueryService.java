package com.dentalclinic.appointment.service;

import com.dentalclinic.appointment.dto.AppointmentResponse;
import com.dentalclinic.appointment.entity.Appointment;
import com.dentalclinic.appointment.entity.AppointmentAction;
import com.dentalclinic.appointment.entity.AppointmentHistory;
import com.dentalclinic.appointment.entity.AppointmentStatus;
import com.dentalclinic.appointment.repository.AppointmentHistoryRepository;
import com.dentalclinic.appointment.repository.AppointmentRepository;
import com.dentalclinic.common.constant.ErrorCode;
import com.dentalclinic.common.exception.BusinessException;
import com.dentalclinic.common.exception.NotFoundException;
import com.dentalclinic.common.response.PageResponse;
import com.dentalclinic.common.util.ClinicTimeProvider;
import com.dentalclinic.doctor.entity.Doctor;
import com.dentalclinic.doctor.entity.DoctorService;
import com.dentalclinic.doctor.repository.DoctorRepository;
import com.dentalclinic.patient.entity.Patient;
import com.dentalclinic.patient.repository.PatientRepository;
import com.dentalclinic.schedule.entity.ScheduleSession;
import com.dentalclinic.schedule.service.SchedulingPolicy;
import com.dentalclinic.schedule.service.DoctorAbsenceService;
import com.dentalclinic.schedule.dto.DoctorAbsenceResponse;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class AppointmentQueryService {

    private static final char LIKE_ESCAPE = '\\';
    private static final List<AppointmentStatus> ACTIVE_SCHEDULE_STATUSES = List.of(
            AppointmentStatus.BOOKED,
            AppointmentStatus.CHECKED_IN,
            AppointmentStatus.IN_PROGRESS
    );
    private static final Set<String> STAFF_SORT_FIELDS = Set.of(
            "scheduledStartAt",
            "appointmentDate",
            "session",
            "queueNumber",
            "status",
            "createdAt",
            "updatedAt"
    );

    private final AppointmentRepository appointmentRepository;
    private final AppointmentHistoryRepository appointmentHistoryRepository;
    private final PatientRepository patientRepository;
    private final DoctorRepository doctorRepository;
    private final ClinicTimeProvider clinicTimeProvider;
    private final SchedulingPolicy schedulingPolicy;
    private final DoctorAbsenceService absenceService;

    public AppointmentQueryService(
            AppointmentRepository appointmentRepository,
            AppointmentHistoryRepository appointmentHistoryRepository,
            PatientRepository patientRepository,
            DoctorRepository doctorRepository,
            ClinicTimeProvider clinicTimeProvider,
            SchedulingPolicy schedulingPolicy,
            DoctorAbsenceService absenceService
    ) {
        this.appointmentRepository = appointmentRepository;
        this.appointmentHistoryRepository = appointmentHistoryRepository;
        this.patientRepository = patientRepository;
        this.doctorRepository = doctorRepository;
        this.clinicTimeProvider = clinicTimeProvider;
        this.schedulingPolicy = schedulingPolicy;
        this.absenceService = absenceService;
    }

    @Transactional(readOnly = true)
    public PageResponse<AppointmentResponse> getPatientAppointments(
            UUID authenticatedUserId,
            String search,
            AppointmentStatus status,
            UUID doctorId,
            UUID serviceId,
            LocalDate fromDate,
            LocalDate toDate,
            int page,
            int size
    ) {
        Patient patient = patientRepository.findByUserId(authenticatedUserId)
                .orElseThrow(() -> new NotFoundException("Không tìm thấy hồ sơ bệnh nhân"));
        return queryAppointments(
                search,
                status,
                patient.getId(),
                doctorId,
                serviceId,
                fromDate,
                toDate,
                page,
                size,
                defaultSort(), false, false
        );
    }

    @Transactional(readOnly = true)
    public AppointmentResponse getPatientAppointment(
            UUID authenticatedUserId,
            UUID appointmentId
    ) {
        Patient patient = patientRepository.findByUserId(authenticatedUserId)
                .orElseThrow(() -> new NotFoundException("Không tìm thấy hồ sơ bệnh nhân"));
        Appointment appointment = appointmentRepository
                .findDetailedByIdAndPatientId(appointmentId, patient.getId())
                .orElseThrow(() -> new NotFoundException("Không tìm thấy lịch hẹn"));
        return toResponse(appointment, cancellationInfo(List.of(appointment)).get(appointment.getId()),
                absenceWarnings(List.of(appointment)).get(appointment.getId()));
    }

    @Transactional(readOnly = true)
    public PageResponse<AppointmentResponse> getDoctorAppointments(
            UUID authenticatedUserId,
            String search,
            AppointmentStatus status,
            UUID patientId,
            UUID serviceId,
            LocalDate fromDate,
            LocalDate toDate,
            int page,
            int size,
            boolean excludeCancelled,
            boolean historyOnly
    ) {
        Doctor doctor = findDoctorByUser(authenticatedUserId);
        return queryAppointments(
                search,
                status,
                patientId,
                doctor.getId(),
                serviceId,
                fromDate,
                toDate,
                page,
                size,
                defaultSort(), excludeCancelled, historyOnly
        );
    }

    @Transactional(readOnly = true)
    public PageResponse<AppointmentResponse> getDoctorTodayAppointments(
            UUID authenticatedUserId,
            String search,
            AppointmentStatus status,
            UUID patientId,
            UUID serviceId,
            int page,
            int size
    ) {
        Doctor doctor = findDoctorByUser(authenticatedUserId);
        LocalDate today = clinicTimeProvider.today();
        return queryAppointments(
                search,
                status,
                patientId,
                doctor.getId(),
                serviceId,
                today,
                today,
                page,
                size,
                Sort.by(
                        Sort.Order.asc("appointmentDate"),
                        Sort.Order.asc("session"),
                        Sort.Order.asc("queueNumber"),
                        Sort.Order.asc("id")
                ), false, false
        );
    }

    @Transactional(readOnly = true)
    public PageResponse<AppointmentResponse> getAdminAppointments(
            String search,
            AppointmentStatus status,
            UUID patientId,
            UUID doctorId,
            UUID serviceId,
            LocalDate fromDate,
            LocalDate toDate,
            int page,
            int size
    ) {
        return queryAppointments(
                search,
                status,
                patientId,
                doctorId,
                serviceId,
                fromDate,
                toDate,
                page,
                size,
                defaultSort(), false, false
        );
    }

    @Transactional(readOnly = true)
    public PageResponse<AppointmentResponse> getStaffAppointments(
            String search,
            AppointmentStatus status,
            UUID doctorId,
            UUID serviceId,
            LocalDate fromDate,
            LocalDate toDate,
            int page,
            int size,
            String sortBy,
            Sort.Direction direction
    ) {
        String resolvedSortBy = normalizeStaffSortField(sortBy);
        Sort.Direction resolvedDirection = direction == null ? Sort.Direction.ASC : direction;
        Sort sort = staffSort(resolvedSortBy, resolvedDirection);
        return queryAppointments(
                search,
                status,
                null,
                doctorId,
                serviceId,
                fromDate,
                toDate,
                page,
                size,
                sort, false, false
        );
    }

    @Transactional(readOnly = true)
    public List<Instant> findActiveScheduledStartsForDoctor(UUID doctorId, Instant fromTime) {
        return appointmentRepository.findScheduledStartTimesByDoctorIdAndStatusesFrom(
                doctorId,
                ACTIVE_SCHEDULE_STATUSES,
                fromTime
        );
    }

    private PageResponse<AppointmentResponse> queryAppointments(
            String search,
            AppointmentStatus status,
            UUID patientId,
            UUID doctorId,
            UUID serviceId,
            LocalDate fromDate,
            LocalDate toDate,
            int page,
            int size,
            Sort sort,
            boolean excludeCancelled,
            boolean historyOnly
    ) {
        validateDateRange(fromDate, toDate);
        Specification<Appointment> specification = buildSpecification(
                search,
                status,
                patientId,
                doctorId,
                serviceId,
                fromDate,
                toDate
        );
        if (historyOnly) {
            specification = specification.and((root, query, criteriaBuilder) ->
                    root.get("status").in(AppointmentStatus.COMPLETED, AppointmentStatus.NO_SHOW));
        } else if (excludeCancelled) {
            specification = specification.and((root, query, criteriaBuilder) ->
                    criteriaBuilder.notEqual(root.get("status"), AppointmentStatus.CANCELLED));
        }
        PageRequest pageRequest = PageRequest.of(page, size, sort);
        Page<Appointment> appointmentPage = appointmentRepository.findAll(specification, pageRequest);
        Map<UUID, CancellationInfo> cancellationInfo = cancellationInfo(appointmentPage.getContent());
        Map<UUID, String> warnings = absenceWarnings(appointmentPage.getContent());
        Page<AppointmentResponse> appointments = appointmentPage.map(appointment ->
                toResponse(appointment, cancellationInfo.get(appointment.getId()), warnings.get(appointment.getId()))
        );
        return PageResponse.from(appointments);
    }

    private Specification<Appointment> buildSpecification(
            String search,
            AppointmentStatus status,
            UUID patientId,
            UUID doctorId,
            UUID serviceId,
            LocalDate fromDate,
            LocalDate toDate
    ) {
        Specification<Appointment> specification = Specification.unrestricted();
        String normalizedSearch = normalizeSearch(search);

        if (normalizedSearch != null) {
            String pattern = "%" + escapeLikePattern(normalizedSearch) + "%";
            specification = specification.and((root, query, criteriaBuilder) -> {
                Expression<String> patientName = criteriaBuilder.lower(
                        root.get("patient").get("fullName")
                );
                Expression<String> patientPhone = criteriaBuilder.lower(
                        root.get("patient").get("phone")
                );
                Expression<String> doctorName = criteriaBuilder.lower(
                        root.get("doctorService").get("doctor").get("user").get("fullName")
                );
                Expression<String> serviceName = criteriaBuilder.lower(
                        root.get("doctorService").get("service").get("name")
                );
                Predicate patientNameMatches = criteriaBuilder.like(
                        patientName,
                        pattern,
                        LIKE_ESCAPE
                );
                Predicate patientPhoneMatches = criteriaBuilder.like(
                        patientPhone,
                        pattern,
                        LIKE_ESCAPE
                );
                Predicate doctorNameMatches = criteriaBuilder.like(
                        doctorName,
                        pattern,
                        LIKE_ESCAPE
                );
                Predicate serviceNameMatches = criteriaBuilder.like(
                        serviceName,
                        pattern,
                        LIKE_ESCAPE
                );
                return criteriaBuilder.or(
                        patientNameMatches,
                        patientPhoneMatches,
                        doctorNameMatches,
                        serviceNameMatches
                );
            });
        }
        if (status != null) {
            specification = specification.and((root, query, criteriaBuilder) ->
                    criteriaBuilder.equal(root.get("status"), status));
        }
        if (patientId != null) {
            specification = specification.and((root, query, criteriaBuilder) ->
                    criteriaBuilder.equal(root.get("patient").get("id"), patientId));
        }
        if (doctorId != null) {
            specification = specification.and((root, query, criteriaBuilder) ->
                    criteriaBuilder.equal(
                            root.get("doctorService").get("doctor").get("id"),
                            doctorId
                    ));
        }
        if (serviceId != null) {
            specification = specification.and((root, query, criteriaBuilder) ->
                    criteriaBuilder.equal(
                            root.get("doctorService").get("service").get("id"),
                            serviceId
                    ));
        }
        if (fromDate != null) {
            specification = specification.and((root, query, criteriaBuilder) ->
                    criteriaBuilder.greaterThanOrEqualTo(
                            root.get("appointmentDate"),
                            fromDate
                    ));
        }
        if (toDate != null) {
            specification = specification.and((root, query, criteriaBuilder) ->
                    criteriaBuilder.lessThanOrEqualTo(root.get("appointmentDate"), toDate));
        }
        return specification;
    }

    private Doctor findDoctorByUser(UUID authenticatedUserId) {
        return doctorRepository.findByUserId(authenticatedUserId)
                .orElseThrow(() -> new NotFoundException("Không tìm thấy hồ sơ bác sĩ"));
    }

    private AppointmentResponse toResponse(
            Appointment appointment,
            CancellationInfo cancellationInfo,
            String absenceWarning
    ) {
        Patient patient = appointment.getPatient();
        DoctorService doctorService = appointment.getDoctorService();
        Doctor doctor = doctorService.getDoctor();
        OffsetDateTime estimatedStartAt = toClinicOffset(appointment.getScheduledStartAt());
        return new AppointmentResponse(
                appointment.getId(),
                patient.getId(),
                patient.getFullName(),
                patient.getPhone(),
                doctor.getId(),
                doctor.getUser().getFullName(),
                doctor.getSpecialization(),
                doctorService.getService().getId(),
                doctorService.getService().getName(),
                appointment.getPreviousAppointment() == null
                        ? null
                        : appointment.getPreviousAppointment().getId(),
                appointment.getAppointmentDate(),
                appointment.getSession(),
                appointment.getQueueNumber().intValue(),
                schedulingPolicy.sessionStart(appointment.getSession()),
                schedulingPolicy.sessionEnd(appointment.getSession()),
                schedulingPolicy.estimatedStartTime(
                        appointment.getSession(),
                        appointment.getQueueNumber()
                ),
                estimatedStartAt,
                appointment.getStatus(),
                toClinicOffset(appointment.getCheckedInAt()),
                toClinicOffset(appointment.getActualStartAt()),
                toClinicOffset(appointment.getActualEndAt()),
                cancellationInfo == null ? null : cancellationInfo.reason(),
                cancellationInfo == null ? null : cancellationInfo.source(),
                cancellationInfo == null ? null : cancellationInfo.cancelledAt(),
                appointment.getCreatedAt(),
                appointment.getUpdatedAt(),
                absenceWarning
        );
    }

    private Map<UUID, String> absenceWarnings(List<Appointment> appointments) {
        Map<UUID, String> warnings = new HashMap<>();
        Map<UUID, List<Appointment>> byDoctor = appointments.stream()
                .filter(a -> a.getStatus() == AppointmentStatus.BOOKED || a.getStatus() == AppointmentStatus.CHECKED_IN)
                .collect(Collectors.groupingBy(a -> a.getDoctorService().getDoctor().getId()));
        byDoctor.forEach((doctorId, items) -> {
            LocalDate from = items.stream().map(Appointment::getAppointmentDate).min(LocalDate::compareTo).orElseThrow();
            LocalDate to = items.stream().map(Appointment::getAppointmentDate).max(LocalDate::compareTo).orElseThrow();
            Map<AbsenceKey, String> reasons = absenceService.find(doctorId, from, to).stream()
                    .collect(Collectors.toMap(a -> new AbsenceKey(a.absenceDate(), a.session()), DoctorAbsenceResponse::reason));
            for (Appointment appointment : items) {
                String reason = reasons.get(new AbsenceKey(appointment.getAppointmentDate(), appointment.getSession()));
                if (reason != null) {
                    warnings.put(appointment.getId(), DoctorAbsenceService.warning(
                            appointment.getDoctorService().getDoctor().getUser().getFullName(), reason));
                }
            }
        });
        return warnings;
    }

    private record AbsenceKey(LocalDate date, ScheduleSession session) {}

    private Map<UUID, CancellationInfo> cancellationInfo(List<Appointment> appointments) {
        List<UUID> cancelledIds = appointments.stream()
                .filter(appointment -> appointment.getStatus() == AppointmentStatus.CANCELLED)
                .map(Appointment::getId)
                .toList();
        if (cancelledIds.isEmpty()) {
            return Map.of();
        }

        Map<UUID, CancellationInfo> result = new HashMap<>();
        appointmentHistoryRepository.findByAppointmentIdsAndAction(
                cancelledIds,
                AppointmentAction.CANCEL
        ).forEach(history -> result.putIfAbsent(
                history.getAppointment().getId(),
                toCancellationInfo(history)
        ));
        return result;
    }

    private CancellationInfo toCancellationInfo(AppointmentHistory history) {
        String source = history.getDetails().path("source").asText(null);
        if (source == null && history.getChangedBy() != null) {
            source = history.getChangedBy().getRole() == com.dentalclinic.user.entity.Role.PATIENT
                    ? "PATIENT_REQUEST"
                    : "CLINIC";
        }
        return new CancellationInfo(history.getReason(), source, history.getCreatedAt());
    }

    private OffsetDateTime toClinicOffset(Instant instant) {
        return instant == null
                ? null
                : clinicTimeProvider.toClinicTime(instant).toOffsetDateTime();
    }

    private void validateDateRange(LocalDate fromDate, LocalDate toDate) {
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw new BusinessException(
                    ErrorCode.INVALID_REQUEST,
                    "Từ ngày không được sau đến ngày"
            );
        }
    }

    private Sort defaultSort() {
        return Sort.by(
                Sort.Order.desc("appointmentDate"),
                Sort.Order.asc("session"),
                Sort.Order.asc("queueNumber"),
                Sort.Order.asc("id")
        );
    }

    private String normalizeStaffSortField(String sortBy) {
        String resolved = sortBy == null || sortBy.isBlank()
                ? "appointmentDate"
                : sortBy.trim();
        if (!STAFF_SORT_FIELDS.contains(resolved)) {
            throw new BusinessException(
                    ErrorCode.INVALID_REQUEST,
                    "Trường sắp xếp lịch hẹn không hợp lệ"
            );
        }
        return resolved;
    }

    private Sort staffSort(String sortBy, Sort.Direction direction) {
        if ("appointmentDate".equals(sortBy)) {
            return Sort.by(
                    new Sort.Order(direction, "appointmentDate"),
                    Sort.Order.asc("session"),
                    Sort.Order.asc("queueNumber"),
                    Sort.Order.asc("id")
            );
        }
        return Sort.by(new Sort.Order(direction, sortBy), Sort.Order.asc("id"));
    }

    private String normalizeSearch(String search) {
        if (search == null) {
            return null;
        }
        String normalized = search.trim().toLowerCase(Locale.ROOT);
        return normalized.isEmpty() ? null : normalized;
    }

    private String escapeLikePattern(String value) {
        return value
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    private record CancellationInfo(String reason, String source, Instant cancelledAt) {
    }
}
