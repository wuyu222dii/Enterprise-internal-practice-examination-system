package com.examsystem.modules.reminder.dto;

public record ReminderConsent(String event, String templateId, boolean accepted) {
}
