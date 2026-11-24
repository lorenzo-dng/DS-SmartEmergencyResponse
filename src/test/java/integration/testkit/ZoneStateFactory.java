package integration.testkit;

import domain.zone.Zone;
import domain.zone.ZoneId;
import node.persistence.EmergencyRepository;
import node.persistence.LoanRepository;
import node.persistence.SqliteDatabase;
import node.persistence.VehicleRepository;
import node.topology.ZoneGridFactory;
import node.zone.ZoneState;

import java.nio.file.Path;
import java.util.Set;

// costruisce una zona che copra tutta la mappa
public final class ZoneStateFactory {

    public static final ZoneId ZONE_ID = ZoneGridFactory.zoneIdOf(0, 0);
    private static final double MAP_LAT_MIN = 44.0;
    private static final double MAP_LAT_MAX = 45.0;
    private static final double MAP_LON_MIN = 12.0;
    private static final double MAP_LON_MAX = 13.0;

    public static ZoneState createZone(Path dbFile) {
        return create(dbFile, ZONE_ID);
    }

    // crea una zona (e simula il riavvio di un nodo, senza ripopolare le mappe)
    public static ZoneState create(Path dbFile, ZoneId zoneId) {
        Zone zone = new Zone(zoneId, MAP_LAT_MIN, MAP_LAT_MAX, MAP_LON_MIN, MAP_LON_MAX, true, true, Set.of()); // la zona copre tutta la mappa
        SqliteDatabase database = new SqliteDatabase(dbFile.toString());
        return new ZoneState(zone, database, new LoanRepository(database), new VehicleRepository(database), new EmergencyRepository(database));
    }
}