package domain.vehicle;

import domain.common.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// unit tests
public class VehicleTest {

    private static final Position BASE_POSITION = new Position(44.5, 12.5);
    private static final Position DESTINATION = new Position(44.6, 12.5);

    private Vehicle vehicle;

    @BeforeEach
    void setUp() {
        vehicle = new Vehicle(new VehicleId("v1"), VehicleCategory.POLICE, BASE_POSITION);
    }

    @Test
    void newVehicle_isAtBase_andNotTravelling() {
        assertTrue(vehicle.isAtBase());
        assertFalse(vehicle.isTravelling());
    }

    @Test
    void enRouteVehicle_isTravelling_andNotAtBase() {
        vehicle.setStatus(VehicleStatus.EN_ROUTE);
        vehicle.setDestination(DESTINATION);
        assertTrue(vehicle.isTravelling());
        assertFalse(vehicle.isAtBase());
    }

    @Test
    void availableVehicleWithDestination_isReturningToBase_soItIsTravellingAndNotAtBase() {
        vehicle.setDestination(BASE_POSITION); // dopo l'intervento: libero, ma ancora in viaggio verso la base
        assertTrue(vehicle.isTravelling());
        assertFalse(vehicle.isAtBase());
    }

    @Test
    void vehicleBackAtBase_afterClearingDestination_isAtBaseAgain() {
        vehicle.setDestination(BASE_POSITION);
        vehicle.setDestination(null); // arrivato alla base
        assertTrue(vehicle.isAtBase());
        assertFalse(vehicle.isTravelling());
    }

    @Test
    void onSceneVehicle_isNeitherAtBaseNorTravelling() {
        vehicle.setStatus(VehicleStatus.ON_SCENE);
        assertFalse(vehicle.isAtBase());
        assertFalse(vehicle.isTravelling());
    }

    @Test
    void reservedVehicle_isNeitherAtBaseNorTravelling() {
        vehicle.setStatus(VehicleStatus.RESERVED);
        assertFalse(vehicle.isAtBase());
        assertFalse(vehicle.isTravelling());
    }
}