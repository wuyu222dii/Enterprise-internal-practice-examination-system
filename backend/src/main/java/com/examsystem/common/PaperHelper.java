package com.examsystem.common;

import com.examsystem.modules.question.entity.QuestionVersion;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

public final class PaperHelper {

    private PaperHelper() {
    }

    public static Map<String, Object> buildPaper(
            String attemptId,
            List<PaperItemSource> items,
            Function<Collection<String>, Map<String, QuestionVersion>> loadVersions
    ) {
        Set<String> versionIds = new LinkedHashSet<>();
        for (PaperItemSource item : items) {
            versionIds.add(item.questionVersionId());
        }
        return buildPaper(attemptId, items, loadVersions.apply(versionIds));
    }

    public static Map<String, Object> buildPaper(
            String attemptId,
            List<PaperItemSource> items,
            Map<String, QuestionVersion> versions
    ) {
        List<Map<String, Object>> paperItems = items.stream().map(item -> {
            QuestionVersion version = versions.get(item.questionVersionId());
            Map<String, Object> dto = new HashMap<>();
            dto.put("itemId", item.itemId());
            dto.put("order", item.order());
            dto.put("questionVersionId", item.questionVersionId());
            dto.put("score", item.score());
            dto.put("type", version.getType());
            dto.put("stem", version.getStem());
            dto.put("options", JsonHelper.toMapList(version.getOptionsJson()));
            return dto;
        }).toList();

        Map<String, Object> paper = new HashMap<>();
        paper.put("attemptId", attemptId);
        paper.put("items", paperItems);
        return paper;
    }

    public record PaperItemSource(String itemId, int order, String questionVersionId, BigDecimal score) {
    }
}
