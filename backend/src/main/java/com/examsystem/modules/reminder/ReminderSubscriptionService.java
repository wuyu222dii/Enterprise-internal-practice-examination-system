package com.examsystem.modules.reminder;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.modules.exam.ExamTaskService;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import com.examsystem.modules.reminder.dto.ReminderConsent;
import com.examsystem.modules.reminder.dto.ReminderOptions;
import com.examsystem.modules.reminder.repository.ReminderSubscriptionRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

@Service
public class ReminderSubscriptionService {

    private final EmployeeRepository employees;
    private final ExamTaskService exams;
    private final WechatReminderGateway gateway;
    private final ReminderSubscriptionRepository subscriptions;

    public ReminderSubscriptionService(EmployeeRepository employees, ExamTaskService exams,
                                       WechatReminderGateway gateway, ReminderSubscriptionRepository subscriptions) {
        this.employees = employees;
        this.exams = exams;
        this.gateway = gateway;
        this.subscriptions = subscriptions;
    }

    public ReminderOptions options(String examId) {
        return resolve(examId, null);
    }

    @Transactional
    public ReminderOptions subscribe(String examId, ReminderConsent consent) {
        return resolve(examId, consent);
    }

    private ReminderOptions resolve(String examId, ReminderConsent consent) {
        var principal = SecurityUtils.requirePrincipal();
        String owner = principal.getEmployeeId();
        // Lock the binding through the duplicate check and insert, including concurrent unbinds.
        var employee = (consent == null ? employees.findById(owner) : employees.findLockedById(owner))
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "账号不可用", 404));
        if (!"active".equals(employee.getStatus()) || !principal.session().matchesWechat(employee.getMiniProgramOpenId())) {
            throw BusinessException.of(ErrorCode.AUTH_WECHAT_REQUIRED, "请重新确认微信绑定", 403);
        }
        List<String> events = eligibleEvents(exams.getExamTaskDetail(examId));
        long revision = employee.getWechatRevision();
        if (consent != null) {
            if (!consent.accepted() || consent.event() == null || !events.contains(consent.event())
                    || !gateway.template().equals(consent.templateId())) {
                throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "订阅条件已变更，请刷新任务", 422);
            }
            subscriptions.addIfAbsent(owner, revision, examId, consent.event(), gateway.template());
        }
        return new ReminderOptions(gateway.template(), events, subscriptions.list(owner, revision, examId));
    }

    private List<String> eligibleEvents(Map<String, Object> task) {
        if (gateway.template().isBlank() || Boolean.TRUE.equals(task.get("resultLocked"))
                || "paused".equals(task.get("runStatus")) || task.containsKey("latestAttemptId")) {
            return List.of();
        }
        if ("notStarted".equals(task.get("lifecycle"))) {
            return List.of("start", "deadline");
        }
        return Boolean.TRUE.equals(task.get("canStartNewAttempt")) ? List.of("deadline") : List.of();
    }
}
