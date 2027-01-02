package com.examsystem.modules.exam;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAttempt;
import com.examsystem.modules.exam.repository.ExamAssignmentRepository;
import com.examsystem.modules.exam.repository.ExamAttemptRepository;
import com.examsystem.modules.exam.repository.ExamRepository;
import org.springframework.stereotype.Component;

@Component
class ExamAccess {

    private static final String EMPLOYEE_EXAM_NOT_FOUND = "未找到可参加的考试";

    private final ExamRepository examRepository;
    private final ExamAssignmentRepository assignmentRepository;
    private final ExamAttemptRepository attemptRepository;

    ExamAccess(
            ExamRepository examRepository,
            ExamAssignmentRepository assignmentRepository,
            ExamAttemptRepository attemptRepository
    ) {
        this.examRepository = examRepository;
        this.assignmentRepository = assignmentRepository;
        this.attemptRepository = attemptRepository;
    }

    Exam lockExam(String id) {
        return examRepository.findLockedById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "考试不存在", 404));
    }

    ExamAttempt getAttempt(String attemptId) {
        return attemptRepository.findById(attemptId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "尝试不存在", 404));
    }

    ExamAttempt lockAttempt(String id) {
        return attemptRepository.findLockedById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "尝试不存在", 404));
    }

    Exam getExam(String id) {
        return examRepository.findById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "考试不存在", 404));
    }

    Exam requireAssignedEmployeeExam(String examId, String employeeId) {
        Exam exam = examRepository.findById(examId).orElseThrow(this::examNotFoundForEmployee);
        if (exam.getPublishedVersionId() == null) {
            throw examNotFoundForEmployee();
        }
        assignmentRepository.findByPublishedVersionIdAndEmployeeId(exam.getPublishedVersionId(), employeeId)
                .orElseThrow(this::examNotFoundForEmployee);
        return exam;
    }

    BusinessException examNotFoundForEmployee() {
        return BusinessException.of(ErrorCode.NOT_FOUND, EMPLOYEE_EXAM_NOT_FOUND, 404);
    }
}
