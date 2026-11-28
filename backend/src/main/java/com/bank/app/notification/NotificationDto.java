package com.bank.app.notification;

import java.time.Instant;
import java.util.UUID;

public record NotificationDto(UUID id, String type, String title, String message, UUID transferId,
                              Instant createdAt, Instant readAt) {
}
