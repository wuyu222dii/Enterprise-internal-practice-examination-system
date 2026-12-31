package com.examsystem.modules.reminder;

import com.examsystem.common.*;
import com.examsystem.modules.exam.ExamService;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.Map;

@RestController
@RequestMapping("/reminders")
public class ReminderController {
    private final JdbcTemplate db;
    private final EmployeeRepository employees;
    private final ExamService exams;
    private final WechatReminderGateway gateway;
    private final MetaFactory meta;

    public ReminderController(JdbcTemplate db, EmployeeRepository employees, ExamService exams,
                              WechatReminderGateway gateway, MetaFactory meta) {
        this.db = db;
        this.employees = employees;
        this.exams = exams;
        this.gateway = gateway;
        this.meta = meta;
    }

    public record Consent(String event, String templateId, boolean accepted) {}

    @GetMapping("/{id}")
    public ApiResponse<Object> options(@PathVariable String id) {
        return ApiResponse.ok(view(id, null), meta.build());
    }

    @PostMapping("/{id}")
    @Transactional
    public ApiResponse<Object> subscribe(@PathVariable String id, @RequestBody Consent consent) {
        return ApiResponse.ok(view(id, consent), meta.build());
    }

    private Map<String, Object> view(String id, Consent consent) {
        var principal = SecurityUtils.requirePrincipal();
        var owner = principal.getEmployeeId();
        var employee = (consent == null ? employees.findById(owner) : employees.findLockedById(owner))
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "账号不可用", 404));
        if (!"active".equals(employee.getStatus()) || !principal.session().matchesWechat(employee.getMiniProgramOpenId())) {
            throw BusinessException.of(ErrorCode.AUTH_WECHAT_REQUIRED, "请重新确认微信绑定", 403);
        }
        var task = exams.getExamTaskDetail(id);
        var events = new ArrayList<String>();
        if (!gateway.template().isBlank() && !Boolean.TRUE.equals(task.get("resultLocked"))
                && !"paused".equals(task.get("runStatus")) && !task.containsKey("latestAttemptId")) {
            if ("notStarted".equals(task.get("lifecycle"))) events.add("start");
            if (!events.isEmpty() || Boolean.TRUE.equals(task.get("canStartNewAttempt"))) events.add("deadline");
        }
        long revision = employee.getWechatRevision();
        if (consent != null) {
            if (!consent.accepted() || !events.contains(consent.event()) || !gateway.template().equals(consent.templateId())) {
                throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "订阅条件已变更，请刷新任务", 422);
            }
            Integer count = db.queryForObject("""
                    select count(*) from exam_subscriptions where employee_id=? and wechat_revision=?
                    and exam_id=? and event_type=?
                    """, Integer.class, owner, revision, id, consent.event());
            if (count == 0) db.update("""
                    insert into exam_subscriptions(id,employee_id,wechat_revision,exam_id,event_type,template_id,state)
                    values(?,?,?,?,?,?,'pending')
                    """, IdGenerator.newId("sub"), owner, revision, id, consent.event(), gateway.template());
        }
        var rows = db.query("""
                select event_type,state from exam_subscriptions where employee_id=? and wechat_revision=? and exam_id=?
                """, (rs,n) -> Map.of("event", rs.getString(1), "state", rs.getString(2)), owner, revision, id);
        return Map.of("templateId", gateway.template(), "events", events, "subscriptions", rows);
    }
}
