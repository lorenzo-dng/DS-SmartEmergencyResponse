package domain.vehicle;

import domain.common.Position;

public class Vehicle {
    private final VehicleId id;
    private final VehicleCategory category;
    private final Position basePosition;
    private Position position;
    private Position destination; // null se il veicolo non è in movimento
    private VehicleStatus status;

    public Vehicle(VehicleId id, VehicleCategory category, Position position) {
        this.id = id;
        this.category = category;
        this.basePosition = position; // la posizione di partenza al caricamento è la base del veicolo
        this.position = position;
        this.destination = null;
        this.status = VehicleStatus.AVAILABLE;
    }

    public VehicleId getId() {
        return id;
    }

    public VehicleCategory getCategory() {
        return category;
    }

    public Position getBasePosition() {
        return basePosition;
    }

    public Position getPosition() {
        return position;
    }

    public void setPosition(Position position) {
        this.position = position;
    }

    public Position getDestination() {
        return destination;
    }

    //imposta la meta verso cui il veicolo si sta dirigendo (emergenza o base)
    public void setDestination(Position destination) {
        this.destination = destination;
    }

    public VehicleStatus getStatus() {
        return status;
    }

    public void setStatus(VehicleStatus status) {
        this.status = status;
    }

    // vero se il veicolo è alla base: libero e senza destinazione
    public boolean isAtBase() {
        return status == VehicleStatus.AVAILABLE && destination == null;
    }

    // vero se il veicolo è in viaggio: verso l'emergenza (EN_ROUTE) oppure verso la base (libero, ma con una destinazione)
    public boolean isTravelling() {
        return status == VehicleStatus.EN_ROUTE || (status == VehicleStatus.AVAILABLE && destination != null);
    }

}