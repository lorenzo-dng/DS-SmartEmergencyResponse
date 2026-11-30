'use strict';

// motore della mappa e stato in tempo reale

const POLL_INTERVAL_MS = 500;
const API_PREFIX = '/api';
const HTTP_NOT_FOUND = 404;
const FULL_CIRCLE_DEGREES = 360;
const ZONE_FILL_OPACITY = 0.12;
const ROUTE_WEIGHT = 3;
const ROUTE_OPACITY = 0.7;
const VEHICLE_ICON_SIZE = 28;
const EMERGENCY_ICON_SIZE = 34;
const STATUS_AVAILABLE = 'AVAILABLE';
const OSM_TILES = 'https://tile.openstreetmap.org/{z}/{x}/{y}.png';
const OSM_ATTRIBUTION = '&copy; OpenStreetMap contributors';
const CATEGORY_ICONS = {
    POLICE: '🚓',
    AMBULANCE: '🚑',
    FIRE_SERVICE: '🚒',
    HELICOPTER: '🚁',
    TECHNICAL_RESCUE: '🛠️',
};
const EMERGENCY_ICONS = {
    CARDIAC_ARREST: '❤️',
    ROAD_ACCIDENT: '💥',
    INJURY: '🩹',
    ASSAULT: '🚨',
    FIRE: '🔥',
    ROAD_OBSTRUCTION: '🚧',
    POWER_GRID_FAILURE: '⚡',
};
const map = L.map('map');
L.tileLayer(OSM_TILES, {maxZoom: 19, attribution: OSM_ATTRIBUTION}).addTo(map); // crea la mappa
const routeLayer = L.layerGroup().addTo(map);
const emergencyMarkers = new Map();
const vehicleMarkers = new Map();
let grid;
let zoneColors = {};
let bases = [];

// recupera il contenuto di un file json
async function loadJson(url) {
    const response = await fetch(url);
    if (!response.ok) {
        throw new Error(`${url}: HTTP ${response.status}`);
    }
    return response.json();
}

// recupera la base per ogni categoria di veicoli in una zona
function readBases(vehiclesByZone) {
    const result = [];
    for (const [zoneId, categories] of Object.entries(vehiclesByZone)) {
        for (const [category, positions] of Object.entries(categories)) {
            const {lat, lon} = positions[0];
            result.push({zoneId, category, lat, lon, total: positions.length, shown: null});
        }
    }
    return result;
}

// disegna tutte le zone nella mappa
function drawZones() {
    grid.zones.forEach((zone, index) => {
        const color = `hsl(${(index * FULL_CIRCLE_DEGREES) / grid.zones.length}, 70%, 42%)`;
        zoneColors[zone.id] = color;
        L.rectangle(zoneBounds(zone), {color, weight: 2, fillOpacity: ZONE_FILL_OPACITY})
            .bindTooltip(zone.id, {permanent: true, direction: 'center', className: 'zone-label'})
            .addTo(map);
    });
    map.fitBounds([[grid.mapLatMin, grid.mapLonMin], [grid.mapLatMax, grid.mapLonMax]]);
}

// calcola il rettangolo geografico di una zona
function zoneBounds(zone) {
    const cellLat = (grid.mapLatMax - grid.mapLatMin) / grid.rows;
    const cellLon = (grid.mapLonMax - grid.mapLonMin) / grid.cols;
    const south = grid.mapLatMin + zone.row * cellLat;
    const west = grid.mapLonMin + zone.col * cellLon;
    return [[south, west], [south + cellLat, west + cellLon]];
}

// disegna tutte le basi delle zone nella mappa
function drawBases() {
    for (const base of bases) {
        base.marker = L.marker([base.lat, base.lon], {icon: baseIcon(base, null), zIndexOffset: -1000}).addTo(map);
    }
}

function baseIcon(base, available) {
    const count = available === null ? `${base.total}` : `${available}/${base.total}`;
    return L.divIcon({
        className: '',
        html: `<span class="base-icon" style="border-color:${zoneColors[base.zoneId]}">${CATEGORY_ICONS[base.category]}<b>${count}</b></span>`,
    });
}

// disegna una linea tratteggiata dal veicolo alla sua destinazione
function renderRoutes(vehicles) {
    routeLayer.clearLayers();
    for (const vehicle of vehicles) {
        const target = vehicle.destination; // null se il veicolo non è in movimento
        if (target) {
            L.polyline([[vehicle.lat, vehicle.lon], [target.lat, target.lon]], {
                color: zoneColors[vehicle.zoneId],
                weight: ROUTE_WEIGHT,
                opacity: ROUTE_OPACITY,
                dashArray: '6 8',
            }).addTo(routeLayer);
        }
    }
}

// aggiorna periodicamente le zone
async function pollLoop() {
    try {
        await poll();
    } catch (error) {
        console.error("Error while updating the map:", error);
    }
    setTimeout(pollLoop, POLL_INTERVAL_MS);
}

// aggiorna lo stato delle zone (solo quelle per cui c'è connessione con la gui)
async function poll() {
    const results = await Promise.all(grid.zones.map(fetchSnapshot));
    renderNodeStatus(results);
    const vehicles = [];
    const emergencies = [];
    const reachableZones = new Set();
    for (const {zone, snapshot} of results) {
        if (snapshot) {
            reachableZones.add(zone.id);
            // Ogni nodo riporta i propri veicoli (anche se in prestito) e le emergenze della propria zona
            vehicles.push(...snapshot.vehicles.map((v) => ({...v, zoneId: zone.id})));
            emergencies.push(...snapshot.emergencies);
        }
    }
    renderEmergencies(emergencies);
    renderVehicles(vehicles, reachableZones);
    renderRoutes(vehicles);
}

// recupera lo stato di una zona
async function fetchSnapshot(zone) {
    try {
        const response = await fetch(`${API_PREFIX}/${zone.id}/snapshot`);
        if (response.ok) {
            return {zone, status: 'up', snapshot: await response.json()};
        }
        return {zone, status: response.status === HTTP_NOT_FOUND ? 'unknown' : 'down', snapshot: null};
    } catch {
        return {zone, status: 'down', snapshot: null};
    }
}

// mostra lo stato delle zone nell'interfaccia
function renderNodeStatus(results) {
    const list = document.getElementById('node-status');
    list.replaceChildren(...results.map(({zone, status}) => {
        const item = document.createElement('li');
        item.className = status;
        item.textContent = zone.id;
        return item;
    }));
}

// mostra le emergenze nella mappa
function renderEmergencies(emergencies) {
    reconcile(
        emergencyMarkers,
        emergencies,
        (e) => L.marker([e.lat, e.lon], {icon: emergencyIcon(e), zIndexOffset: 500})
            .bindTooltip(`${e.type} (${e.severity}, ${e.status})`)
            .addTo(map),
        (marker, e) => {
            marker.setIcon(emergencyIcon(e));
            marker.setTooltipContent(`${e.type} (${e.severity}, ${e.status})`);
        },
    );
}


// aggiorna i marker (veicoli, emergenze o basi)
function reconcile(markers, items, create, update) {
    const seen = new Set();
    for (const item of items) {
        seen.add(item.id);
        if (markers.has(item.id)) {
            update(markers.get(item.id), item);
        } else {
            markers.set(item.id, create(item));
        }
    }
    for (const [id, entry] of markers) {
        if (!seen.has(id)) {
            (entry.marker ?? entry).remove();
            markers.delete(id);
        }
    }
}

function emergencyIcon(emergency) {
    return L.divIcon({
        className: '',
        iconSize: [EMERGENCY_ICON_SIZE, EMERGENCY_ICON_SIZE],
        html: `<div class="emergency-icon severity-${emergency.severity.toLowerCase()}">${EMERGENCY_ICONS[emergency.type]}</div>`,
    });
}

// mostra i veicoli sulla mappa
function renderVehicles(vehicles, reachableZones) {
    const {availableAtBase, awayFromBase} = splitByBase(vehicles);
    updateBaseBadges(availableAtBase, reachableZones);
    reconcile(vehicleMarkers, awayFromBase, createVehicleEntry, updateVehicleEntry);
}

// divide i veicoli tra quelli alla base e quelli fuori base
function splitByBase(vehicles) {
    const availableAtBase = new Map(); // chiave della base -> numero di veicoli liberi
    const awayFromBase = [];
    for (const vehicle of vehicles) {
        if (isAtBase(vehicle)) {
            const key = baseKey(vehicle.zoneId, vehicle.category);
            availableAtBase.set(key, (availableAtBase.get(key) ?? 0) + 1);
        } else {
            awayFromBase.push(vehicle);
        }
    }
    return {availableAtBase, awayFromBase};
}

// chiave di una base dei veicoli
function baseKey(zoneId, category) {
    return `${zoneId}|${category}`;
}

// aggiorna l'etichetta numerica dei veicoli alla base
function updateBaseBadges(availableAtBase, reachableZones) {
    for (const base of bases) {
        const available = reachableZones.has(base.zoneId) ? availableAtBase.get(baseKey(base.zoneId, base.category)) ?? 0 : null; // calcola il valore sull'etichetta
        if (base.shown !== available) { // se il valore mostrato sull'etichetta è diverso da quello calcolato
            base.shown = available;
            base.marker.setIcon(baseIcon(base, available));
        }
    }
}

// crea un oggetto veicolo con determinate informazioni
function createVehicleEntry(vehicle) {
    return {
        marker: L.marker([vehicle.lat, vehicle.lon], {icon: vehicleIcon(vehicle)}).addTo(map),
        status: vehicle.status,
        from: {lat: vehicle.lat, lon: vehicle.lon},
        to: {lat: vehicle.lat, lon: vehicle.lon},
        startedAt: performance.now(),
    };
}

function vehicleIcon(vehicle) {
    return L.divIcon({
        className: '',
        iconSize: [VEHICLE_ICON_SIZE, VEHICLE_ICON_SIZE],
        html: `<div class="vehicle-icon state-${vehicle.status.toLowerCase()}">${CATEGORY_ICONS[vehicle.category]}</div>`,
    });
}

// aggiorna un veicolo sulla mappa (ma non lo sposta)
function updateVehicleEntry(entry, vehicle) {
    if (entry.status !== vehicle.status) {
        entry.status = vehicle.status;
        entry.marker.setIcon(vehicleIcon(vehicle));
    }
    const current = entry.marker.getLatLng();
    entry.from = {lat: current.lat, lon: current.lng};
    entry.to = {lat: vehicle.lat, lon: vehicle.lon};
    entry.startedAt = performance.now();
}

// controlla se un veicolo è alla base
function isAtBase(vehicle) {
    return vehicle.status === STATUS_AVAILABLE && vehicle.destination === null;
}

// fa muovere il veicolo sulla mappa ogni 500 ms
function animate(now) {
    for (const entry of vehicleMarkers.values()) {
        const fraction = Math.min(1, (now - entry.startedAt) / POLL_INTERVAL_MS);
        entry.marker.setLatLng([
            entry.from.lat + (entry.to.lat - entry.from.lat) * fraction,
            entry.from.lon + (entry.to.lon - entry.from.lon) * fraction,
        ]);
    }
    requestAnimationFrame(animate);
}

async function start() {
    [grid, bases] = await Promise.all([
        loadJson('grid.json'),
        loadJson('vehicles.json').then(readBases), // riceve come parametro il risultato di loadJson('vehicles.json')
    ]);
    drawZones();
    drawBases();
    document.dispatchEvent(new Event('configuration-loaded'));
    requestAnimationFrame(animate);
    await pollLoop();
}

start().catch((error) => {
    document.getElementById('map').textContent = `Failed to load configuration: ${error.message}`;
});