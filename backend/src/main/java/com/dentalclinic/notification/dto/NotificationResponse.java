package com.dentalclinic.notification.dto;

import java.time.Instant;
import java.util.UUID;

public record NotificationResponse(UUID id, UUID appointmentId, String title, String content,
                                   Instant createdAt, Instant readAt) {}
