package com.examsystem.modules.learning;

import com.examsystem.common.JsonHelper;
import com.examsystem.common.protection.FieldCipher;
import com.examsystem.common.protection.ProtectedColumn;
import com.examsystem.modules.learning.dto.PersonalLearningReport.Review;
import com.examsystem.modules.learning.dto.PersonalLearningReport.Score;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Only scored mocks and submitted practice answers. No formal exam data or answer text leaves this reader. */
@Repository
class LearningHistory {
    private static final int FETCH_SIZE = 500;

    private final JdbcTemplate jdbc;
    private final ProtectedColumn.MockDetail detail;
    private final ProtectedColumn.Mock answers;

    LearningHistory(JdbcTemplate jdbc, FieldCipher cipher) {
        this.jdbc = jdbc;
        this.detail = new ProtectedColumn.MockDetail(cipher);
        this.answers = new ProtectedColumn.Mock(cipher);
    }

    record Topic(String bank, String bankName, String categoryId, String pointId, String name) {}
    record Event(String employee, Instant at, Topic topic, boolean mock, boolean answered, boolean correct) {}

    private static final String DIMENSIONS = """
            s.employee_id, s.question_bank_id, b.name, v.category_id_snapshot,
            v.knowledge_point_id_snapshot, coalesce(v.knowledge_point_name_snapshot, v.category_name_snapshot) as topic
            """;

    private static Topic topic(ResultSet rs) throws SQLException {
        return new Topic(rs.getString("question_bank_id"), rs.getString("name"),
                rs.getString("category_id_snapshot"), rs.getString("knowledge_point_id_snapshot"),
                rs.getString("topic"));
    }

    List<Score> recentScores(String employeeId, ZoneId zone) {
        return jdbc.query("""
                select b.name, r.created_at, r.total_score, r.max_score
                from mock_results r join mock_attempts m on m.id = r.mock_attempt_id
                join question_banks b on b.id = m.question_bank_id
                where m.employee_id = ? and m.status = 'completed'
                order by r.created_at desc, r.id desc limit 10
                """, (rs, n) -> new Score(rs.getTimestamp(2).toInstant().atZone(zone).toLocalDate(),
                rs.getString(1), rs.getBigDecimal(3), rs.getBigDecimal(4)), employeeId);
    }

    List<Review> reviews(String employee, Instant now) {
        return jdbc.query("""
                select b.id, b.name, min(w.review_due_at), sum(case when w.review_due_at <= ? then 1 else 0 end)
                from wrong_book_entries w join questions q on q.id = w.question_id
                join question_banks b on b.id = q.question_bank_id
                join question_versions v on v.question_id = q.id
                where w.employee_id = ? and w.status = 'cleared' and w.review_due_at is not null
                  and q.status = 'active' and b.status = 'active' and b.practice_enabled
                  and v.status = 'active'
                  and v.version_no = (select max(x.version_no) from question_versions x where x.question_id=q.id)
                group by b.id, b.name order by min(w.review_due_at), b.id
                """, (row, n) -> new Review(row.getString(1), row.getString(2),
                row.getTimestamp(3).toInstant(), row.getInt(4)), Timestamp.from(now), employee);
    }

    void scan(String employee, Instant from, Instant to, Consumer<Event> sink) {
        query("select " + DIMENSIONS + """
                , a.answered_at, a.is_correct
                from practice_sessions s join practice_answers a on a.practice_session_id = s.id
                join question_banks b on b.id = s.question_bank_id
                join question_versions v on v.id = a.question_version_id
                where a.answered_at >= ? and a.answered_at < ?
                """, employee, from, to, "", row -> sink.accept(new Event(row.getString("employee_id"),
                row.getTimestamp("answered_at").toInstant(), topic(row), false, true, row.getBoolean("is_correct"))));

        // Read the protected per-paper marks once per attempt, in paper order. Empty saves count as unanswered.
        Map<String, Boolean> marks = new HashMap<>();
        query("select " + DIMENSIONS + """
                , i.id, r.created_at, a.answer_json,
                case when i.item_order = 1 then r.detail_json end as first_detail
                from mock_attempts s join mock_results r on r.mock_attempt_id = s.id
                join mock_paper_items i on i.mock_attempt_id = s.id
                join question_banks b on b.id = s.question_bank_id
                join question_versions v on v.id = i.question_version_id
                left join mock_answers a on a.paper_item_id = i.id and a.mock_attempt_id = s.id
                where s.status = 'completed' and r.created_at >= ? and r.created_at < ?
                """, employee, from, to, " order by s.id, i.item_order", row -> {
            String first = row.getString("first_detail");
            if (first != null) {
                marks.clear();
                for (var item : JsonHelper.toMapList(detail.convertToEntityAttribute(first))) {
                    marks.put((String) item.get("itemId"), Boolean.TRUE.equals(item.get("isCorrect")));
                }
            }
            String answer = answers.convertToEntityAttribute(row.getString("answer_json"));
            boolean answered = JsonHelper.toStringList(answer).stream().anyMatch(value -> !value.isBlank());
            sink.accept(new Event(row.getString("employee_id"), row.getTimestamp("created_at").toInstant(),
                    topic(row), true, answered, Boolean.TRUE.equals(marks.get(row.getString("id")))));
        });
    }

    private void query(String sql, String employee, Instant from, Instant to,
                       String ordering, RowCallbackHandler action) {
        jdbc.query(connection -> {
            var ps = connection.prepareStatement(sql + (employee == null ? "" : " and s.employee_id = ?") + ordering);
            ps.setTimestamp(1, Timestamp.from(from));
            ps.setTimestamp(2, Timestamp.from(to));
            if (employee != null) {
                ps.setString(3, employee);
            }
            ps.setFetchSize(FETCH_SIZE);
            return ps;
        }, action);
    }
}
