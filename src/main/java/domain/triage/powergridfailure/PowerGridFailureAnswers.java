package domain.triage.powergridfailure;

import domain.triage.common.Answer;

public record PowerGridFailureAnswers(PowerGridExtent extent, Answer exposedWires) {
}