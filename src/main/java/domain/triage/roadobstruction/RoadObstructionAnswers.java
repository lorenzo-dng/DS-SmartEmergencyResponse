package domain.triage.roadobstruction;

import domain.triage.common.Answer;

public record RoadObstructionAnswers(ObstacleType obstacleType, Answer roadBlocked, Answer injuries) {
}