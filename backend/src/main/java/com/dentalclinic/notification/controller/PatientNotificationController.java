package com.dentalclinic.notification.controller;

import com.dentalclinic.auth.security.CurrentUser;
import com.dentalclinic.auth.security.UserPrincipal;
import com.dentalclinic.common.response.ApiResponse;
import com.dentalclinic.common.response.PageResponse;
import com.dentalclinic.notification.dto.NotificationResponse;
import com.dentalclinic.notification.service.NotificationService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.UUID;

@RestController
@RequestMapping("/api/patient/notifications")
@PreAuthorize("hasRole('PATIENT')")
@Validated
@RequiredArgsConstructor
public class PatientNotificationController {
    private final NotificationService service;

    @GetMapping
    public ApiResponse<PageResponse<NotificationResponse>> list(@CurrentUser UserPrincipal user,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ApiResponse.success(service.getNotifications(user.getId(), page, size));
    }

    @GetMapping("/unread-count")
    public ApiResponse<Long> unreadCount(@CurrentUser UserPrincipal user) {
        return ApiResponse.success(service.unreadCount(user.getId()));
    }

    @PatchMapping("/{id}/read")
    public ApiResponse<Void> markRead(@CurrentUser UserPrincipal user, @PathVariable UUID id) {
        service.markRead(user.getId(), id);
        return ApiResponse.success(null);
    }
}
