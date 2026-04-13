package com.interview.service;

public enum InterviewPhase {
    INTRO, PROJECT, KNOWLEDGE, CODING, DONE;

    public InterviewPhase next() {
        InterviewPhase[] values = values();
        int idx = this.ordinal() + 1;
        return idx < values.length ? values[idx] : DONE;
    }
}
