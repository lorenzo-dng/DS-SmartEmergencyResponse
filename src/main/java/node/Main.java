package node;

import communication.contractnet.ContractNetNodeClient;
import communication.loan.LoanNodeClient;
import domain.zone.Zone;
import domain.zone.ZoneId;
import io.vertx.core.Vertx;
import node.config.NodeConfig;
import node.contractor.Contractor;
import node.persistence.EmergencyRepository;
import node.persistence.LoanRepository;
import node.persistence.SqliteDatabase;
import node.persistence.VehicleRepository;
import node.server.NodeServer;
import node.topology.ZoneGridFactory;
import node.vehicle.VehicleLifecycleManager;
import node.vehicle.VehiclePopulator;
import node.vehicle.VehicleRecovery;
import node.zone.CrossZoneAssignment;
import node.zone.EmergencyDispatcher;
import node.zone.LocalAssignment;
import node.zone.ZoneState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Map;

public class Main {

    private static final Logger log = LoggerFactory.getLogger(Main.class);

    public static void main(String[] args) {

        // Zone configuration and topology

        NodeConfig config = NodeConfig.fromEnvironment();
        ZoneId myZoneId = ZoneGridFactory.zoneIdOf(config.zoneRow(), config.zoneCol());
        Map<ZoneId, Zone> grid = ZoneGridFactory.buildGrid(config.gridRows(), config.gridCols(), config.mapLatMin(), config.mapLatMax(), config.mapLonMin(), config.mapLonMax());
        Zone myZone = grid.get(myZoneId);
        if (myZone == null) {
            throw new IllegalStateException("Zone not found in computed grid: " + myZoneId);
        }

        // Persistence and state

        SqliteDatabase database = new SqliteDatabase(config.dbPath());
        LoanRepository loanRepository = new LoanRepository(database);
        VehicleRepository vehicleRepository = new VehicleRepository(database);
        EmergencyRepository emergencyRepository = new EmergencyRepository(database);
        ZoneState zoneState = new ZoneState(myZone, database, loanRepository, vehicleRepository, emergencyRepository);

        // Initial population

        VehiclePopulator.populate(zoneState, Path.of(config.vehiclesConfigPath()));

        // Vert.x runtime and clients

        Vertx vertx = Vertx.vertx();
        ContractNetNodeClient contractNetClient = new ContractNetNodeClient(vertx, config::addressFor, config.neighborTimeoutMs());
        LoanNodeClient client = new LoanNodeClient(vertx, config::addressFor, config.neighborTimeoutMs(), config.loanRetryIntervalMs());

        // Domain and coordination components

        LocalAssignment localAssignment = new LocalAssignment(zoneState);
        CrossZoneAssignment crossZoneAssignment = new CrossZoneAssignment(zoneState, localAssignment, contractNetClient, myZone.getNeighbors());
        EmergencyDispatcher emergencyDispatcher = new EmergencyDispatcher(zoneState, localAssignment, crossZoneAssignment);
        VehicleLifecycleManager lifecycleManager = new VehicleLifecycleManager(zoneState, localAssignment, vertx, vehicleRepository, client, config.timeScale());
        VehicleRecovery recovery = new VehicleRecovery(zoneState, vertx, client, config.timeScale(), lifecycleManager);
        Contractor contractor = new Contractor(zoneState, vehicleRepository, vertx, config.reservationTimeoutMs());

        // Restoration of saved state

        zoneState.restoreEmergencies();
        recovery.restoreVehicles(vehicleRepository.loadAll());

        // HTTP server startup

        vertx.deployVerticle(new NodeServer(config.httpPort(), zoneState, localAssignment, contractor, lifecycleManager, emergencyDispatcher, recovery))
                .onSuccess(deploymentId -> log.info("Node started: zone {} (row={}, col={}), listening on port {}", myZoneId.value(), config.zoneRow(), config.zoneCol(), config.httpPort()))
                .onFailure(err -> {
                    log.error("Node failed to start", err);
                    System.exit(1);
                });
    }
}