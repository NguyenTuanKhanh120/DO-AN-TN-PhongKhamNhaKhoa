package com.dentalclinic.notification.service;

import com.dentalclinic.common.exception.NotFoundException;
import com.dentalclinic.common.response.PageResponse;
import com.dentalclinic.common.util.ClinicTimeProvider;
import com.dentalclinic.notification.dto.NotificationResponse;
import com.dentalclinic.notification.entity.Notification;
import com.dentalclinic.notification.repository.NotificationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class NotificationService {
    private final NotificationRepository repository;
    private final ClinicTimeProvider timeProvider;

    @Transactional
    public void create(UUID userId, UUID appointmentId, UUID absenceId, String content) {
        Notification notification = new Notification();
        notification.setUserId(userId);
        notification.setAppointmentId(appointmentId);
        notification.setAbsenceId(absenceId);
        notification.setTitle("Thông báo bác sĩ vắng lịch khám");
        notification.setContent(content);
        notification.setCreatedAt(timeProvider.now());
        repository.save(notification);
    }

    @Transactional(readOnly = true)
    public PageResponse<NotificationResponse> getNotifications(UUID userId, int page, int size) {
        return PageResponse.from(repository.findAllByUserId(userId,
                PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt", "id")))
                .map(n -> new NotificationResponse(n.getId(), n.getAppointmentId(), n.getTitle(),
                        n.getContent(), n.getCreatedAt(), n.getReadAt())));
    }

    @Transactional(readOnly = true)
    public long unreadCount(UUID userId) {
        return repository.countByUserIdAndReadAtIsNull(userId);
    }

    @Transactional
    public void markRead(UUID userId, UUID notificationId) {
        if (!repository.existsByIdAndUserId(notificationId, userId)) {
            throw new NotFoundException("Không tìm thấy thông báo");
        }
        repository.markRead(notificationId, userId, timeProvider.now());
    }
}
