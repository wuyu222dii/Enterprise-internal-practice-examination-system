package com.examsystem.modules.reminder.dto;

import java.util.List;

public record ReminderOptions(String templateId, List<String> events, List<Subscription> subscriptions) {

    public record Subscription(String event, String state) {
    }
}
