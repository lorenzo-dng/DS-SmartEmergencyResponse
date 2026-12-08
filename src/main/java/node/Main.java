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
import node.zone.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Map;

// crea una zona
public class Main {

    private static final Logger log = LoggerFactory.getLogger(Main.class);

    public static void main(String[] args) {

        // 1) Configurazione e topologia della zona
        NodeConfig config = NodeConfig.fromEnvironment(); // legge i parametri della zona da creare dalle variabili d'ambiente Docker (proprie del container avviato)
        ZoneId myZoneId = ZoneGridFactory.zoneIdOf(config.zoneRow(), config.zoneCol()); // definisce l'id della zona
        Map<ZoneId, Zone> grid = ZoneGridFactory.buildGrid(config.gridRows(), config.gridCols(), config.mapLatMin(), config.mapLatMax(), config.mapLonMin(), config.mapLonMax()); // costruisce la griglia
        Zone myZone = grid.get(myZoneId); // crea la zona (cercandola per id nella mappa restituita dalla creazione della griglia)
        if (myZone == null) {
            throw new IllegalStateException("Zone not found in computed grid: " + myZoneId);
        }

        // 2) Persistenza e stato
        SqliteDatabase database = new SqliteDatabase(config.dbPath());
        LoanRepository loanRepository = new LoanRepository(database); // inizializza il repository dei prestiti cross-zona
        VehicleRepository vehicleRepository = new VehicleRepository(database);
        EmergencyRepository emergencyRepository = new EmergencyRepository(database);
        ZoneState zoneState = new ZoneState(myZone, database, loanRepository, vehicleRepository, emergencyRepository); //inizializza lo stato della zona

        // 3) Popolamento iniziale
        VehiclePopulator.populate(zoneState, Path.of(config.vehiclesConfigPath())); // popola i veicoli iniziali della zona

        // 4) Runtime Vert.x e client
        Vertx vertx = Vertx.vertx();
        ContractNetNodeClient contractNetClient = new ContractNetNodeClient(vertx, config::addressFor, config.neighborTimeoutMs());
        LoanNodeClient client = new LoanNodeClient(vertx, config::addressFor, config.neighborTimeoutMs(), config.handoffRetryIntervalMs());

        // 5) Componenti di dominio e coordinamento
        LocalAssignment localAssignment = new LocalAssignment(zoneState);
        CrossZoneAssignment crossZoneAssignment = new CrossZoneAssignment(zoneState, localAssignment, contractNetClient, myZone.getNeighbors());
        EmergencyDispatcher emergencyDispatcher = new EmergencyDispatcher(zoneState, localAssignment, crossZoneAssignment);
        VehicleLifecycleManager lifecycleManager = new VehicleLifecycleManager(zoneState, localAssignment, vertx, vehicleRepository, client, config.timeScale());
        VehicleRecovery recovery = new VehicleRecovery(zoneState, vertx, client, config.timeScale(), lifecycleManager);
        Contractor contractor = new Contractor(zoneState, vehicleRepository, vertx, config.reservationTimeoutMs());

        // 6) Ripristino dello stato salvato (è fondamentale che sia qui e non nel verticle perche è un'operazione bloccante dato che accede al db, e l'event loop non dovrebbe mai bloccarsi)
        zoneState.restoreEmergencies(); // ricarica dal db le emergenze aperte
        recovery.restoreVehicles(vehicleRepository.loadAll()); // ricarica dal db i veicoli non AVAILABLE

        // 7) Avvio del server HTTP
        vertx.deployVerticle(new NodeServer(config.httpPort(), zoneState, localAssignment, contractor, lifecycleManager, emergencyDispatcher, recovery)) // avvia il server http (prima ricostruisce quanto è accaduto durante il crash)
                .onSuccess(deploymentId -> log.info("Node started: zone {} (row={}, col={}), listening on port {}", myZoneId.value(), config.zoneRow(), config.zoneCol(), config.httpPort()))
                .onFailure(err -> {
                    log.error("Node failed to start", err);
                    System.exit(1);
                });
    }
}