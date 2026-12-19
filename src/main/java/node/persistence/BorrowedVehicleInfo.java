package node.persistence;

import domain.vehicle.VehicleCategory;
import domain.zone.ZoneId;

public record BorrowedVehicleInfo(VehicleCategory category, ZoneId contractorZoneId, boolean confirmationAcked,
                                  Long deadlineMillis, boolean deadlineAcked) {

    public static BorrowedVehicleInfo requested(VehicleCategory category, ZoneId contractorZoneId) {
        return new BorrowedVehicleInfo(category, contractorZoneId, false, null, false);
    }

    public BorrowedVehicleInfo withConfirmationAcked() {
        return new BorrowedVehicleInfo(category, contractorZoneId, true, deadlineMillis, deadlineAcked);
    }

    public BorrowedVehicleInfo withDeadline(long newDeadlineMillis) {
        return new BorrowedVehicleInfo(category, contractorZoneId, confirmationAcked, newDeadlineMillis, false);
    }

    public BorrowedVehicleInfo withDeadlineAcked() {
        return new BorrowedVehicleInfo(category, contractorZoneId, confirmationAcked, deadlineMillis, true);
    }

    public boolean isUnconfirmedFrom(ZoneId contractorZoneId, VehicleCategory category) {
        return this.contractorZoneId.equals(contractorZoneId) && this.category == category && !confirmationAcked;
    }
}