package com.examsystem.modules.learning;

import com.examsystem.modules.learning.LearningHistory.Event;

class AnswerCounts {
    int answered;
    int correct;
    int unanswered;

    void add(Event event) {
        if (!event.answered()) {
            unanswered++;
            return;
        }
        answered++;
        if (event.correct()) {
            correct++;
        }
    }

    double ratio() {
        return answered == 0 ? 1 : (double) correct / answered;
    }
}
