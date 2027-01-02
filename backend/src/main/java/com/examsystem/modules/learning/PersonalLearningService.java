package com.examsystem.modules.learning;

import com.examsystem.modules.learning.LearningHistory.Event;
import com.examsystem.modules.learning.LearningHistory.Topic;
import com.examsystem.modules.learning.dto.PersonalLearningReport;
import com.examsystem.modules.learning.dto.PersonalLearningReport.Daily;
import com.examsystem.modules.learning.dto.PersonalLearningReport.Recommendation;
import com.examsystem.modules.learning.dto.PersonalLearningReport.Totals;
import com.examsystem.modules.practice.repository.PracticeSessionItemRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.IntStream;

@Service
class PersonalLearningService {
    private static final int REPORT_DAYS = 30;
    private static final int MIN_ANSWERS = 3;
    private static final int RECOMMENDATION_LIMIT = 6;

    private final LearningHistory history;
    private final PracticeSessionItemRepository items;
    private final ZoneId zone;

    PersonalLearningService(LearningHistory history, PracticeSessionItemRepository items,
                            @Value("${exam.display.timezone:Asia/Shanghai}") String timezone) {
        this.history = history;
        this.items = items;
        this.zone = ZoneId.of(timezone);
    }

    private static final class Pair {
        final AnswerCounts practice = new AnswerCounts();
        final AnswerCounts mock = new AnswerCounts();

        void add(Event event) {
            (event.mock() ? mock : practice).add(event);
        }

        Daily daily(LocalDate day) {
            return new Daily(day, totals(practice), totals(mock));
        }

        static Totals totals(AnswerCounts counts) {
            return new Totals(counts.answered, counts.correct, counts.unanswered);
        }
    }

    private record Breakdown(Topic topic, boolean mock) {
    }

    private record Scope(String bank, String category, String point) {
    }

    @Transactional(readOnly = true)
    public PersonalLearningReport personal() {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        Instant now = Instant.now();
        LocalDate today = now.atZone(zone).toLocalDate();
        Map<LocalDate, Pair> recent = new TreeMap<>();
        IntStream.range(0, REPORT_DAYS).forEach(offset -> recent.put(today.minusDays(offset), new Pair()));
        Pair all = new Pair();
        Set<LocalDate> days = new HashSet<>();
        Map<Breakdown, AnswerCounts> topics = new HashMap<>();
        history.scan(employeeId, Instant.EPOCH, now, event -> {
            LocalDate day = event.at().atZone(zone).toLocalDate();
            days.add(day);
            all.add(event);
            Pair daily = recent.get(day);
            if (daily == null) {
                return;
            }
            daily.add(event);
            if (event.topic().categoryId() != null && event.topic().name() != null) {
                Breakdown topic = new Breakdown(event.topic(), event.mock());
                topics.computeIfAbsent(topic, key -> new AnswerCounts()).add(event);
            }
        });

        return new PersonalLearningReport(days.size(), Pair.totals(all.practice), Pair.totals(all.mock),
                recent.entrySet().stream().map(e -> e.getValue().daily(e.getKey())).toList(),
                history.recentScores(employeeId, zone), recommendations(topics), history.reviews(employeeId, now));
    }

    private List<Recommendation> recommendations(Map<Breakdown, AnswerCounts> topics) {
        var ranked = topics.entrySet().stream()
                .filter(e -> e.getValue().answered >= MIN_ANSWERS && e.getValue().correct < e.getValue().answered)
                .sorted(Comparator.<Map.Entry<Breakdown, AnswerCounts>>comparingDouble(e -> e.getValue().ratio())
                        .thenComparingInt(e -> -e.getValue().answered).thenComparing(e -> e.getKey().topic().name()))
                .limit(RECOMMENDATION_LIMIT).toList();
        Map<Scope, Integer> available = new HashMap<>();
        ranked.stream().map(e -> e.getKey().topic().bank()).distinct().forEach(bank -> {
            for (var candidate : items.candidates(bank)) {
                available.merge(new Scope(bank, candidate.getCategoryId(), null), 1, Integer::sum);
                if (candidate.getKnowledgePointId() != null) {
                    Scope point = new Scope(bank, candidate.getCategoryId(), candidate.getKnowledgePointId());
                    available.merge(point, 1, Integer::sum);
                }
            }
        });
        List<Recommendation> result = new ArrayList<>();
        for (var entry : ranked) {
            Topic t = entry.getKey().topic();
            AnswerCounts counts = entry.getValue();
            int count = available.getOrDefault(new Scope(t.bank(), t.categoryId(), t.pointId()), 0);
            result.add(new Recommendation(counts.answered, counts.correct, counts.unanswered,
                    entry.getKey().mock() ? "mock" : "practice", t.bank(), t.bankName(),
                    t.categoryId(), t.pointId(), t.name(), count));
        }
        return result;
    }
}
