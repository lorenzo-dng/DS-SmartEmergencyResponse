package communication.contractnet;

import domain.emergency.EmergencyId;
import domain.vehicle.VehicleCategory;
import domain.zone.ZoneId;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.ArrayList;
import java.util.List;

public record ProposalSubmission(EmergencyId emergencyId, VehicleCategory category, ZoneId contractorZoneId,
                                 List<VehicleOffer> vehicleOffers, int availableFleetCount) {

    public JsonObject toJson() {
        JsonArray offersJson = new JsonArray();
        for (VehicleOffer offer : vehicleOffers) {
            offersJson.add(offer.toJson());
        }
        return new JsonObject()
                .put("emergencyId", emergencyId.value())
                .put("category", category.name())
                .put("contractorZoneId", contractorZoneId.value())
                .put("vehicleOffers", offersJson)
                .put("availableFleetCount", availableFleetCount);
    }

    public static ProposalSubmission fromJson(JsonObject json) {
        List<VehicleOffer> vehicleOffers = new ArrayList<>();
        JsonArray offersJson = json.getJsonArray("vehicleOffers");
        for (int i = 0; i < offersJson.size(); i++) {
            vehicleOffers.add(VehicleOffer.fromJson(offersJson.getJsonObject(i)));
        }
        return new ProposalSubmission(
                new EmergencyId(json.getString("emergencyId")),
                VehicleCategory.valueOf(json.getString("category")),
                new ZoneId(json.getString("contractorZoneId")),
                vehicleOffers,
                json.getInteger("availableFleetCount"));
    }
}