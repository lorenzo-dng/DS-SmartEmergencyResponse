package integration.persistence;

import domain.common.Position;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import node.persistence.SqliteDatabase;
import node.persistence.VehicleRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// integration tests
class SqliteDatabaseTransactionTest {

    private static final VehicleId VEHICLE_ID = new VehicleId("v1");
    private static final Position VEHICLE_START_POSITION = new Position(44.5, 12.5);
    private static final Position VEHICLE_DESTINATION_POSITION = new Position(44.6, 12.5);
    private static final double BATTERY_LEVEL = 80.0;

    @TempDir
    Path tempDir;

    @Test
    void failureInsideTransaction_rollsBackAllWrites() {
        SqliteDatabase database = new SqliteDatabase(tempDir.resolve("node.db").toString());
        VehicleRepository vehicleRepository = new VehicleRepository(database);
        assertThrows(IllegalStateException.class, () -> database.inTransaction(conn -> { // salva un veicolo lanciando un eccezione
            vehicleRepository.save(conn, VEHICLE_ID, VehicleStatus.EN_ROUTE, VEHICLE_START_POSITION, VEHICLE_DESTINATION_POSITION, BATTERY_LEVEL, null, null, null);
            throw new IllegalStateException("Simulated failure after the first write"); // l'eccezione viene lanciata, il salvataggio non dovrebbe essere stato salvato
        }));
        assertTrue(vehicleRepository.loadAll().isEmpty()); // verifica che il veicolo non è stato salvato
    }
}