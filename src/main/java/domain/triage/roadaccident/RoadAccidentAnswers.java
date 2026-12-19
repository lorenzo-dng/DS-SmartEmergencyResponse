package domain.triage.roadaccident;

import domain.triage.common.Answer;

public record RoadAccidentAnswers(VehiclesInvolved numVehicles, Answer injuries, Answer trapped) {
}