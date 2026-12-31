package com.examsystem.modules.reminder;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Delivery never runs in an exam transaction or on the auto-submit scheduler thread. */
@Component
public class ReminderDispatcher {
    private static final Logger log = LoggerFactory.getLogger(ReminderDispatcher.class);
    private final JdbcTemplate db;
    private final WechatReminderGateway gateway;
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32));

    public ReminderDispatcher(JdbcTemplate db, WechatReminderGateway gateway) {
        this.db = db;
        this.gateway = gateway;
    }

    @PreDestroy
    public void close() { pool.shutdownNow(); }

    @Scheduled(fixedDelayString = "${exam.scheduler.reminders-ms:5000}")
    public void poll() {
        if (gateway.template().isEmpty() || pool.getQueue().remainingCapacity() < 16) return;
        // A timeout or process exit after claiming may already have consumed this one-time consent.
        db.update("update exam_subscriptions set state='unknown' where state='sending' and updated_at < ?",
                Timestamp.from(Instant.now().minusSeconds(300)));
        db.update("""
                update exam_subscriptions s set state='expired', updated_at=current_timestamp
                where s.state='pending' and (s.template_id<>? or
                  not exists (select 1 from employees p where p.id=s.employee_id and p.status='active'
                    and p.wechat_revision=s.wechat_revision and p.mini_program_open_id is not null)
                  or exists (select 1 from exams e where e.id=s.exam_id and
                   (e.lifecycle in ('cancelled','ended') or (e.run_status='normal' and
                    case when s.event_type='start' then e.open_start_at else e.stop_attempt_at end <= current_timestamp))))
                """, gateway.template());
        var ids = db.queryForList("""
                select s.id from exam_subscriptions s join exams e on e.id=s.exam_id
                where s.state='pending' and e.run_status='normal' and not e.result_locked
                and case when s.event_type='start' then e.open_start_at else e.stop_attempt_at end <= ?
                and (s.event_type='start' or e.open_start_at <= current_timestamp)
                order by s.updated_at limit 16
                """, String.class, Timestamp.from(Instant.now().plusSeconds(1800)));
        for (String id : ids) pool.execute(() -> deliver(id));
    }

    private void deliver(String id) {
        if (db.update("update exam_subscriptions set state='sending',updated_at=current_timestamp where id=? and state='pending'", id) != 1)
            return;
        String state = "unknown";
        try {
            // Re-read eligibility after claiming. Jobs for a replaced binding never inherit its next OpenID.
            var rows = db.query("""
                    select p.mini_program_open_id, e.id, e.title, s.event_type, e.open_start_at, e.stop_attempt_at
                    from exam_subscriptions s
                    join employees p on p.id=s.employee_id and p.wechat_revision=s.wechat_revision
                    join exams e on e.id=s.exam_id
                    join exam_assignments a on a.published_version_id=e.published_version_id and a.employee_id=p.id
                    where s.id=? and s.template_id=? and p.status='active' and p.mini_program_open_id is not null
                      and e.lifecycle not in ('draft','ended','cancelled')
                      and not exists (select 1 from exam_attempts t where t.exam_id=e.id and t.employee_id=p.id)
                      and e.run_status='normal' and not e.result_locked
                    """, (rs,n) -> new Delivery(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getTimestamp(5).toInstant(), rs.getTimestamp(6).toInstant()), id, gateway.template());
            if (rows.isEmpty()) {
                state = Boolean.TRUE.equals(db.queryForObject("""
                        select count(*)>0 from exam_subscriptions s join exams e on e.id=s.exam_id
                        where s.id=? and (e.run_status='paused' or e.result_locked) and e.lifecycle<>'cancelled'
                        """, Boolean.class, id)) ? "pending" : "expired";
            } else {
                var job = rows.get(0);
                var at = job.event().equals("start") ? job.start() : job.stop();
                var now = Instant.now();
                if (!at.isAfter(now)) state = "expired";
                else if (at.isAfter(now.plusSeconds(1800)) || (job.event().equals("deadline") && job.start().isAfter(now)))
                    state = "pending";
                else state = gateway.send(job.receiver(), job.exam(), job.title(), job.event(), at);
            }
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            log.warn("Exam reminder {} delivery not confirmed ({})", id, ex.getClass().getSimpleName());
        } finally {
            db.update("update exam_subscriptions set state=?,updated_at=current_timestamp where id=? and state='sending'", state, id);
        }
    }

    private record Delivery(String receiver, String exam, String title, String event, Instant start, Instant stop) {}
}
