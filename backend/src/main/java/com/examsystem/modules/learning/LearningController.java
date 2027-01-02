package com.examsystem.modules.learning;

import com.examsystem.common.ApiResponse;
import com.examsystem.common.MetaFactory;
import com.examsystem.modules.learning.dto.LearningSummary;
import com.examsystem.modules.learning.dto.PersonalLearningReport;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LearningController {
    private final PersonalLearningService personalReports;
    private final LearningSummaryService summaries;
    private final MetaFactory meta;

    public LearningController(PersonalLearningService personalReports, LearningSummaryService summaries,
                              MetaFactory meta) {
        this.personalReports = personalReports;
        this.summaries = summaries;
        this.meta = meta;
    }

    @GetMapping("/practice/report")
    public ApiResponse<PersonalLearningReport> personal() {
        return ApiResponse.ok(personalReports.personal(), meta.build());
    }

    @GetMapping("/admin/learning/summary")
    public ApiResponse<LearningSummary> summary(@RequestParam(required = false) String month) {
        return ApiResponse.ok(summaries.summary(month), meta.build());
    }
}
