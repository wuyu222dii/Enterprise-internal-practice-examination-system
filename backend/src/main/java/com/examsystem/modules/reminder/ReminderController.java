package com.examsystem.modules.reminder;

import com.examsystem.common.ApiResponse;
import com.examsystem.common.MetaFactory;
import com.examsystem.modules.reminder.dto.ReminderConsent;
import com.examsystem.modules.reminder.dto.ReminderOptions;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/reminders")
public class ReminderController {

    private final ReminderSubscriptionService subscriptions;
    private final MetaFactory meta;

    public ReminderController(ReminderSubscriptionService subscriptions, MetaFactory meta) {
        this.subscriptions = subscriptions;
        this.meta = meta;
    }

    @GetMapping("/{id}")
    public ApiResponse<ReminderOptions> options(@PathVariable String id) {
        return ApiResponse.ok(subscriptions.options(id), meta.build());
    }

    @PostMapping("/{id}")
    public ApiResponse<ReminderOptions> subscribe(@PathVariable String id, @RequestBody ReminderConsent consent) {
        return ApiResponse.ok(subscriptions.subscribe(id, consent), meta.build());
    }
}
