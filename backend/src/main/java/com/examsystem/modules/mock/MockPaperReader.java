package com.examsystem.modules.mock;

import com.examsystem.common.JsonHelper;
import com.examsystem.modules.mock.entity.MockAnswer;
import com.examsystem.modules.mock.entity.MockPaperItem;
import com.examsystem.modules.mock.repository.MockAnswerRepository;
import com.examsystem.modules.mock.repository.MockPaperItemRepository;
import com.examsystem.modules.question.QuestionService;
import com.examsystem.modules.question.entity.QuestionVersion;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
class MockPaperReader {
    private final MockPaperItemRepository paperItemRepository;
    private final MockAnswerRepository answerRepository;
    private final QuestionService questionService;

    MockPaperReader(
            MockPaperItemRepository paperItemRepository,
            MockAnswerRepository answerRepository,
            QuestionService questionService
    ) {
        this.paperItemRepository = paperItemRepository;
        this.answerRepository = answerRepository;
        this.questionService = questionService;
    }

    record AnsweredItem(MockPaperItem item, QuestionVersion version, List<String> answer) {
    }

    List<AnsweredItem> read(String attemptId) {
        List<MockPaperItem> items = paperItemRepository.findByMockAttemptIdOrderByItemOrderAsc(attemptId);
        Map<String, QuestionVersion> versions = questionService.requireVersions(items.stream()
                .map(MockPaperItem::getQuestionVersionId)
                .collect(Collectors.toCollection(LinkedHashSet::new)));
        Map<String, List<String>> answersByItem = new HashMap<>();
        for (MockAnswer answer : answerRepository.findByMockAttemptId(attemptId)) {
            answersByItem.put(answer.getPaperItemId(), JsonHelper.toStringList(answer.getAnswerJson()));
        }
        return items.stream().map(item -> new AnsweredItem(item, versions.get(item.getQuestionVersionId()),
                answersByItem.getOrDefault(item.getId(), List.of()))).toList();
    }
}
