package com.examsystem.modules.reminder.repository;

import com.examsystem.common.IdGenerator;
import com.examsystem.modules.reminder.dto.ReminderOptions.Subscription;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

@Repository
public class ReminderSubscriptionRepository {

    private final JdbcTemplate db;

    public ReminderSubscriptionRepository(JdbcTemplate db) {
        this.db = db;
    }

    public void addIfAbsent(String owner, long revision, String examId, String event, String template) {
        Integer count = db.queryForObject("""
                select count(*) from exam_subscriptions where employee_id=? and wechat_revision=?
                and exam_id=? and event_type=?
                """, Integer.class, owner, revision, examId, event);
        if (Integer.valueOf(0).equals(count)) {
            db.update("""
                    insert into exam_subscriptions(id,employee_id,wechat_revision,exam_id,event_type,template_id,state)
                    values(?,?,?,?,?,?,'pending')
                    """, IdGenerator.newId("sub"), owner, revision, examId, event, template);
        }
    }

    public List<Subscription> list(String owner, long revision, String examId) {
        return db.query("""
                select event_type,state from exam_subscriptions where employee_id=? and wechat_revision=? and exam_id=?
                """, (rs, index) -> new Subscription(rs.getString(1), rs.getString(2)), owner, revision, examId);
    }

    public List<String> findDue(String template, Instant now, int batchSize, long noticeSeconds) {
        // A timeout or process exit after claiming may already have consumed this one-time consent.
        db.update("update exam_subscriptions set state='unknown' where state='sending' and updated_at < ?",
                Timestamp.from(now.minusSeconds(300)));
        db.update("""
                update exam_subscriptions s set state='expired', updated_at=current_timestamp
                where s.state='pending' and (s.template_id<>? or
                  not exists (select 1 from employees p where p.id=s.employee_id and p.status='active'
                    and p.wechat_revision=s.wechat_revision and p.mini_program_open_id is not null)
                  or exists (select 1 from exams e where e.id=s.exam_id and
                   (e.lifecycle in ('cancelled','ended') or (e.run_status='normal' and
                    case when s.event_type='start' then e.open_start_at else e.stop_attempt_at end <= current_timestamp))))
                """, template);
        return db.queryForList("""
                select s.id from exam_subscriptions s join exams e on e.id=s.exam_id
                where s.state='pending' and e.run_status='normal' and not e.result_locked
                and case when s.event_type='start' then e.open_start_at else e.stop_attempt_at end <= ?
                and (s.event_type='start' or e.open_start_at <= current_timestamp)
                order by s.updated_at limit ?
                """, String.class, Timestamp.from(now.plusSeconds(noticeSeconds)), batchSize);
    }

    public boolean claim(String id) {
        return db.update("""
                update exam_subscriptions set state='sending',updated_at=current_timestamp
                where id=? and state='pending'
                """, id) == 1;
    }

    public record Delivery(String receiver, String exam, String title, String event, Instant start, Instant stop) {
    }

    public List<Delivery> eligibleDelivery(String id, String template) {
        // Re-read eligibility after claiming. Jobs for a replaced binding never inherit its next OpenID.
        return db.query("""
                select p.mini_program_open_id, e.id, e.title, s.event_type, e.open_start_at, e.stop_attempt_at
                from exam_subscriptions s
                join employees p on p.id=s.employee_id and p.wechat_revision=s.wechat_revision
                join exams e on e.id=s.exam_id
                join exam_assignments a on a.published_version_id=e.published_version_id and a.employee_id=p.id
                where s.id=? and s.template_id=? and p.status='active' and p.mini_program_open_id is not null
                  and e.lifecycle not in ('draft','ended','cancelled')
                  and not exists (select 1 from exam_attempts t where t.exam_id=e.id and t.employee_id=p.id)
                  and e.run_status='normal' and not e.result_locked
                """, (rs, index) -> new Delivery(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getTimestamp(5).toInstant(), rs.getTimestamp(6).toInstant()), id, template);
    }

    public boolean suspended(String id) {
        return Boolean.TRUE.equals(db.queryForObject("""
                select count(*)>0 from exam_subscriptions s join exams e on e.id=s.exam_id
                where s.id=? and (e.run_status='paused' or e.result_locked) and e.lifecycle<>'cancelled'
                """, Boolean.class, id));
    }

    public void finish(String id, String state) {
        db.update("update exam_subscriptions set state=?,updated_at=current_timestamp where id=? and state='sending'",
                state, id);
    }
}
