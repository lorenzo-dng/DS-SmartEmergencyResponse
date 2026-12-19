package domain.triage.fire;

import domain.triage.common.Answer;

public record FireAnswers(FireType fireType, FireSize size, Answer dangerToPeopleOrBuildings) {
}