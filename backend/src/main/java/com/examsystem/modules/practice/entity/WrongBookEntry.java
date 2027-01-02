package com.examsystem.modules.practice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Entity
@Table(name = "wrong_book_entries")
public class WrongBookEntry {
    @Id
    private String id;

    @Column(name = "employee_id", nullable = false, length = 32)
    private String employeeId;

    @Column(name = "question_version_id", nullable = false, length = 32)
    private String questionVersionId;

    @Column(name = "question_id", length = 32)
    private String questionId;

    @Column(name = "wrong_count", nullable = false)
    private int wrongCount;

    @Column(name = "last_wrong_at")
    private Instant lastWrongAt;

    @Column(name = "review_step", nullable = false)
    private int reviewStep;

    @Column(name = "review_due_at")
    private Instant reviewDueAt;

    @Column(nullable = false, length = 20)
    private String status = "pending";

    @UpdateTimestamp @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getEmployeeId() { return employeeId; }
    public void setEmployeeId(String employeeId) { this.employeeId = employeeId; }
    public String getQuestionVersionId() { return questionVersionId; }
    public void setQuestionVersionId(String questionVersionId) { this.questionVersionId = questionVersionId; }
    public String getQuestionId() { return questionId; }
    public void setQuestionId(String questionId) { this.questionId = questionId; }
    public int getWrongCount() { return wrongCount; }
    public void recordMistake(Instant now) {
        wrongCount++;
        lastWrongAt = now;
        status = "pending";
        reviewStep = 0;
        reviewDueAt = null;
    }

    public void recordCorrect(Instant now) {
        if ("pending".equals(status)) {
            status = "cleared";
            if (wrongCount >= 2) {
                reviewDueAt = now.plus(1, ChronoUnit.DAYS);
            }
        } else if (reviewDueAt != null && !now.isBefore(reviewDueAt)) {
            reviewDueAt = switch (++reviewStep) {
                case 1 -> now.plus(3, ChronoUnit.DAYS);
                case 2 -> now.plus(7, ChronoUnit.DAYS);
                default -> null;
            };
        }
    }

    public Instant getReviewDueAt() { return reviewDueAt; }
    public Instant getLastWrongAt() { return lastWrongAt; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Instant getUpdatedAt() { return updatedAt; }
}
