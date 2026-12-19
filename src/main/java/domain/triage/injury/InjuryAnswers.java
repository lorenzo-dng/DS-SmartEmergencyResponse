package domain.triage.injury;

import domain.triage.common.Answer;

public record InjuryAnswers(BodyPartCategory bodyPart, Answer conscious, Answer movement, Answer bleeding) {
}