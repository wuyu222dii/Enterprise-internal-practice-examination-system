package com.examsystem.modules.question.entity;

import com.examsystem.common.JsonColumn;
import com.examsystem.common.protection.ProtectedColumn;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.CreationTimestamp;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "question_versions")
public class QuestionVersion {

    @Id
    private String id;

    @Column(name = "question_id", nullable = false, length = 32)
    private String questionId;

    @Column(name = "essay_alternatives", nullable = false)
    private boolean essayAlternatives;

    @Column(name = "version_no", nullable = false)
    private int versionNo;

    @Column(nullable = false, length = 20)
    private String type;

    @Column(nullable = false, columnDefinition = "text")
    private String stem;

    @JsonColumn
    @Column(name = "options_json", nullable = false)
    private String optionsJson;

    @Convert(converter = ProtectedColumn.Standard.class)
    @JsonColumn
    @Column(name = "standard_answer", nullable = false)
    private String standardAnswer;

    @Convert(converter = ProtectedColumn.Explanation.class)
    @Column(columnDefinition = "text")
    private String explanation;

    @Column(nullable = false, length = 20)
    private String difficulty = "medium";

    @Column(name = "default_score", nullable = false)
    private BigDecimal defaultScore = BigDecimal.ONE;

    @Column(nullable = false, length = 20)
    private String status = "active";

    @Column(name = "category_id_snapshot", length = 32)
    private String categoryIdSnapshot;

    @Column(name = "category_name_snapshot", length = 200)
    private String categoryNameSnapshot;

    @Column(name = "knowledge_point_id_snapshot", length = 32)
    private String knowledgePointIdSnapshot;

    @Column(name = "knowledge_point_name_snapshot", length = 200)
    private String knowledgePointNameSnapshot;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public boolean isEssayAlternatives() { return essayAlternatives; }
    public void setEssayAlternatives(boolean value) { this.essayAlternatives = value; }
    public String getCategoryIdSnapshot() { return categoryIdSnapshot; }
    public void setCategoryIdSnapshot(String value) { this.categoryIdSnapshot = value; }
    public String getCategoryNameSnapshot() { return categoryNameSnapshot; }
    public void setCategoryNameSnapshot(String value) { this.categoryNameSnapshot = value; }
    public String getKnowledgePointIdSnapshot() { return knowledgePointIdSnapshot; }
    public void setKnowledgePointIdSnapshot(String value) { this.knowledgePointIdSnapshot = value; }
    public String getKnowledgePointNameSnapshot() { return knowledgePointNameSnapshot; }
    public void setKnowledgePointNameSnapshot(String value) { this.knowledgePointNameSnapshot = value; }
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getQuestionId() { return questionId; }
    public void setQuestionId(String questionId) { this.questionId = questionId; }
    public int getVersionNo() { return versionNo; }
    public void setVersionNo(int versionNo) { this.versionNo = versionNo; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getStem() { return stem; }
    public void setStem(String stem) { this.stem = stem; }
    public String getOptionsJson() { return optionsJson; }
    public void setOptionsJson(String optionsJson) { this.optionsJson = optionsJson; }
    public String getStandardAnswer() { return standardAnswer; }
    public void setStandardAnswer(String standardAnswer) { this.standardAnswer = standardAnswer; }
    public String getExplanation() { return explanation; }
    public void setExplanation(String explanation) { this.explanation = explanation; }
    public String getDifficulty() { return difficulty; }
    public void setDifficulty(String difficulty) { this.difficulty = difficulty; }
    public BigDecimal getDefaultScore() { return defaultScore; }
    public void setDefaultScore(BigDecimal defaultScore) { this.defaultScore = defaultScore; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Instant getCreatedAt() { return createdAt; }
}
