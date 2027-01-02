package com.examsystem.modules.retention.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;

@Repository
public class HistoryRetentionRepository {

    public record ExamCounts(int attempts, int answers, int results, int paperItems) {
    }

    public record StudyCounts(int practiceSessions, int mockAttempts, int wrongBook) {
    }

    private final JdbcTemplate jdbcTemplate;

    public HistoryRetentionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public ExamCounts deleteClosedExamHistory(Instant before) {
        Timestamp cutoff = Timestamp.from(before);
        String stale = """
                SELECT a.id FROM exam_attempts a JOIN exams e ON a.exam_id=e.id
                WHERE e.lifecycle IN ('ended', 'cancelled') AND e.closed_at < ?
                """;
        int answers = deleteChildren("exam_answers", "exam_attempt_id", stale, cutoff);
        int results = deleteChildren("exam_results", "exam_attempt_id", stale, cutoff);
        int items = deleteChildren("exam_paper_items", "exam_attempt_id", stale, cutoff);
        int attempts = deleteChildren("exam_attempts", "id", stale, cutoff);
        return new ExamCounts(attempts, answers, results, items);
    }

    public StudyCounts deleteStudyHistory(Instant before) {
        Timestamp cutoff = Timestamp.from(before);
        String practice = """
                SELECT s.id FROM practice_sessions s WHERE s.status IN ('completed','finished','abandoned')
                AND COALESCE(s.finished_at, s.created_at) < ?
                AND NOT EXISTS (SELECT 1 FROM practice_answers a
                    WHERE a.practice_session_id=s.id AND a.answered_at >= ?)
                """;
        String mock = """
                SELECT m.id FROM mock_attempts m WHERE m.status IN ('completed','abandoned','terminated')
                AND COALESCE(m.terminated_at, m.created_at) < ?
                AND NOT EXISTS (SELECT 1 FROM mock_answers a WHERE a.mock_attempt_id=m.id AND a.confirmed_at >= ?)
                AND NOT EXISTS (SELECT 1 FROM mock_results r WHERE r.mock_attempt_id=m.id AND r.created_at >= ?)
                """;
        deleteChildren("practice_answers", "practice_session_id", practice, cutoff, cutoff);
        deleteChildren("practice_session_items", "practice_session_id", practice, cutoff, cutoff);
        int sessions = deleteChildren("practice_sessions", "id", practice, cutoff, cutoff);
        deleteChildren("mock_answers", "mock_attempt_id", mock, cutoff, cutoff, cutoff);
        deleteChildren("mock_results", "mock_attempt_id", mock, cutoff, cutoff, cutoff);
        deleteChildren("mock_paper_items", "mock_attempt_id", mock, cutoff, cutoff, cutoff);
        int attempts = deleteChildren("mock_attempts", "id", mock, cutoff, cutoff, cutoff);
        int wrong = jdbcTemplate.update("""
                DELETE FROM wrong_book_entries WHERE updated_at < ? AND
                (status='cleared' OR employee_id IN (SELECT id FROM employees WHERE status='disabled' AND updated_at < ?))
                """, cutoff, cutoff);
        return new StudyCounts(sessions, attempts, wrong);
    }

    private int deleteChildren(String table, String key, String stale, Timestamp... limits) {
        return jdbcTemplate.update("DELETE FROM " + table + " WHERE " + key + " IN (" + stale + ")", (Object[]) limits);
    }
}
