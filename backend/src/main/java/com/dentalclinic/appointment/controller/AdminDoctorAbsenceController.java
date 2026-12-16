package com.dentalclinic.appointment.controller;

import com.dentalclinic.appointment.dto.DoctorAbsenceAnnouncementResponse;
import com.dentalclinic.appointment.dto.DoctorAbsenceRequest;
import com.dentalclinic.appointment.service.DoctorAbsenceAnnouncementService;
import com.dentalclinic.auth.security.CurrentUser;
import com.dentalclinic.auth.security.UserPrincipal;
import com.dentalclinic.common.response.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/doctor-absences")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminDoctorAbsenceController {
    private final DoctorAbsenceAnnouncementService service;

    @PostMapping("/preview")
    public ApiResponse<DoctorAbsenceAnnouncementResponse> preview(@Valid @RequestBody DoctorAbsenceRequest request) {
        return ApiResponse.success(service.preview(request));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<DoctorAbsenceAnnouncementResponse> announce(@CurrentUser UserPrincipal admin,
            @Valid @RequestBody DoctorAbsenceRequest request) {
        return ApiResponse.success(service.announce(admin.getId(), request));
    }
}
