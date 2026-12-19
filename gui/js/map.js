'use strict';

const POLL_INTERVAL_MS = 500;
const FETCH_TIMEOUT_MS = 1500;
const latestResults = new Map();
const MIN_ANIMATION_MS = POLL_INTERVAL_MS / 2;
const MAX_ANIMATION_MS = POLL_INTERVAL_MS * 2;
const ANIMATION_STRETCH = 1.1;
let renderScheduled = false;
const API_PREFIX = '/api';
const HTTP_NOT_FOUND = 404;
const FULL_CIRCLE_DEGREES = 360;
const ZONE_FILL_OPACITY = 0.12;
const ROUTE_WEIGHT = 3;
const ROUTE_OPACITY = 0.7;
const VEHICLE_ICON_SIZE = 40;
const VEHICLE_ICON_ANCHOR = VEHICLE_ICON_SIZE / 2;
const EMERGENCY_ICON_SIZE = 34;
const STATUS_AVAILABLE = 'AVAILABLE';
const STATUS_RESERVED = 'RESERVED';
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
const BASE_PANE_Z_INDEX = 420;
const ROUTE_PANE_Z_INDEX = 450;
map.createPane('basePane').style.zIndex = BASE_PANE_Z_INDEX;
map.createPane('routePane').style.zIndex = ROUTE_PANE_Z_INDEX;
L.tileLayer(OSM_TILES, {maxZoom: 19, attribution: OSM_ATTRIBUTION}).addTo(map);
const routeLayer = L.layerGroup().addTo(map);
const emergencyMarkers = new Map();
const vehicleMarkers = new Map();
let grid;
let zoneColors = {};
let bases = [];

async function loadJson(url) {
    const response = await fetch(url);
    if (!response.ok) {
        throw new Error(`${url}: HTTP ${response.status}`);
    }
    return response.json();
}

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

function zoneBounds(zone) {
    const cellLat = (grid.mapLatMax - grid.mapLatMin) / grid.rows;
    const cellLon = (grid.mapLonMax - grid.mapLonMin) / grid.cols;
    const south = grid.mapLatMin + zone.row * cellLat;
    const west = grid.mapLonMin + zone.col * cellLon;
    return [[south, west], [south + cellLat, west + cellLon]];
}

function drawBases() {
    for (const base of bases) {
        base.marker = L.marker([base.lat, base.lon], {icon: baseIcon(base, null), pane: 'basePane'}).addTo(map);
    }
}

function baseIcon(base, available) {
    const count = available === null ? `${base.total}` : `${available}/${base.total}`;
    return L.divIcon({
        className: '',
        html: `<span class="base-icon" style="border-color:${zoneColors[base.zoneId]}"><span class="base-category-icon">${CATEGORY_ICONS[base.category]}</span><b>${count}</b></span>`,
        iconSize: [0, 0]
    });
}

function renderRoutes(vehicles) {
    routeLayer.clearLayers();
    for (const vehicle of vehicles) {
        const target = vehicle.destination;
        if (!target) {
            continue;
        }
        const end = isReturningToBase(vehicle) ? routeEndAtBaseEdge(vehicle) : [target.lat, target.lon];
        if (end) {
            L.polyline([[vehicle.lat, vehicle.lon], end], {
                color: zoneColors[vehicle.zoneId],
                weight: ROUTE_WEIGHT,
                opacity: ROUTE_OPACITY,
                dashArray: '6 8',
                pane: 'routePane'
            }).addTo(routeLayer);
        }
    }
}

function isReturningToBase(vehicle) {
    return vehicle.status === STATUS_AVAILABLE && vehicle.destination !== null;
}

function routeEndAtBaseEdge(vehicle) {
    const base = bases.find((b) => b.zoneId === vehicle.zoneId && b.category === vehicle.category);
    const icon = base?.marker.getElement()?.firstElementChild;
    if (!icon) {
        return [vehicle.destination.lat, vehicle.destination.lon];
    }
    const {width, height} = icon.getBoundingClientRect();
    const center = map.latLngToContainerPoint([vehicle.destination.lat, vehicle.destination.lon]);
    const from = map.latLngToContainerPoint([vehicle.lat, vehicle.lon]);
    const dx = from.x - center.x;
    const dy = from.y - center.y;
    const scale = Math.min(width / 2 / Math.abs(dx), height / 2 / Math.abs(dy));
    if (scale >= 1) {
        return null;
    }
    const edge = map.containerPointToLatLng(L.point(center.x + dx * scale, center.y + dy * scale));
    return [edge.lat, edge.lng];
}

async function pollZoneLoop(zone) {
    latestResults.set(zone.id, await fetchSnapshot(zone));
    scheduleRender();
    setTimeout(() => pollZoneLoop(zone), POLL_INTERVAL_MS);
}

function scheduleRender() {
    if (!renderScheduled) {
        renderScheduled = true;
        requestAnimationFrame(() => {
            renderScheduled = false;
            renderAllZones();
        });
    }
}

function renderAllZones() {
    try {
        const results = grid.zones.map((zone) => latestResults.get(zone.id) ?? {
            zone,
            status: 'unknown',
            snapshot: null
        });
        renderNodeStatus(results);
        const vehicles = [];
        const emergencies = [];
        const reachableZones = new Set();
        for (const {zone, snapshot} of results) {
            if (snapshot) {
                reachableZones.add(zone.id);
                vehicles.push(...snapshot.vehicles.map((v) => ({...v, zoneId: zone.id})));
                emergencies.push(...snapshot.emergencies);
            }
        }
        renderEmergencies(emergencies);
        renderVehicles(vehicles, reachableZones);
        renderRoutes(vehicles);
    } catch (error) {
        console.error("Error while updating the map:", error);
    }
}

async function fetchSnapshot(zone) {
    try {
        const response = await fetch(`${API_PREFIX}/${zone.id}/snapshot`, {signal: AbortSignal.timeout(FETCH_TIMEOUT_MS)});
        if (response.ok) {
            return {zone, status: 'up', snapshot: await response.json()};
        }
        return {zone, status: response.status === HTTP_NOT_FOUND ? 'unknown' : 'down', snapshot: null};
    } catch {
        return {zone, status: 'down', snapshot: null};
    }
}

function renderNodeStatus(results) {
    const list = document.getElementById('node-status');
    list.replaceChildren(...results.map(({zone, status}) => {
        const item = document.createElement('li');
        item.className = status;
        item.textContent = zone.id;
        return item;
    }));
}

function renderEmergencies(emergencies) {
    reconcile(
        emergencyMarkers,
        emergencies,
        (e) => L.marker([e.lat, e.lon], {icon: emergencyIcon(e), zIndexOffset: 500})
            .bindTooltip(emergencyTooltip(e))
            .addTo(map),
        (marker, e) => {
            marker.setIcon(emergencyIcon(e));
            marker.setTooltipContent(emergencyTooltip(e));
        },
    );
}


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
        html: `<div class="emergency-icon">${EMERGENCY_ICONS[emergency.type]}</div>`,
    });
}

function emergencyTooltip(emergency) {
    return emergency.severity;
}

function renderVehicles(vehicles, reachableZones) {
    const {availableAtBase, awayFromBase} = splitByBase(vehicles);
    updateBaseBadges(availableAtBase, reachableZones);
    reconcile(vehicleMarkers, awayFromBase, createVehicleEntry, updateVehicleEntry);
}

function splitByBase(vehicles) {
    const availableAtBase = new Map();
    const awayFromBase = [];
    for (const vehicle of vehicles) {
        if (isAtBase(vehicle) || isReservedAtBase(vehicle)) {
            const key = baseKey(vehicle.zoneId, vehicle.category);
            availableAtBase.set(key, (availableAtBase.get(key) ?? 0) + 1);
        } else {
            awayFromBase.push(vehicle);
        }
    }
    return {availableAtBase, awayFromBase};
}

function isAtBase(vehicle) {
    return vehicle.status === STATUS_AVAILABLE && vehicle.destination === null;
}

function baseKey(zoneId, category) {
    return `${zoneId}|${category}`;
}

function isReservedAtBase(vehicle) {
    return vehicle.status === STATUS_RESERVED && vehicle.destination === null;
}

function updateBaseBadges(availableAtBase, reachableZones) {
    for (const base of bases) {
        const available = reachableZones.has(base.zoneId) ? availableAtBase.get(baseKey(base.zoneId, base.category)) ?? 0 : null;
        if (base.shown !== available) {
            base.shown = available;
            base.marker.setIcon(baseIcon(base, available));
        }
    }
}

function createVehicleEntry(vehicle) {
    const now = performance.now();
    return {
        marker: L.marker([vehicle.lat, vehicle.lon], {icon: vehicleIcon(vehicle)}).addTo(map),
        from: {lat: vehicle.lat, lon: vehicle.lon},
        to: {lat: vehicle.lat, lon: vehicle.lon},
        startedAt: now,
        duration: POLL_INTERVAL_MS,
        lastChangeAt: now,
    };
}

function vehicleIcon(vehicle) {
    const zoneColor = zoneColors[vehicle.zoneId] ?? 'transparent';
    return L.divIcon({
        className: '',
        iconSize: [VEHICLE_ICON_SIZE, VEHICLE_ICON_SIZE],
        iconAnchor: [VEHICLE_ICON_ANCHOR, VEHICLE_ICON_ANCHOR],
        html: `<div class="vehicle-icon"><span style="--zone-color: ${zoneColor};">${CATEGORY_ICONS[vehicle.category]}</span></div>`,
    });
}

function updateVehicleEntry(entry, vehicle) {
    if (vehicle.lat === entry.to.lat && vehicle.lon === entry.to.lon) {
        return;
    }
    const now = performance.now();
    const current = entry.marker.getLatLng();
    const interval = Math.min(MAX_ANIMATION_MS, Math.max(MIN_ANIMATION_MS, now - entry.lastChangeAt));
    entry.from = {lat: current.lat, lon: current.lng};
    entry.to = {lat: vehicle.lat, lon: vehicle.lon};
    entry.duration = interval * ANIMATION_STRETCH;
    entry.startedAt = now;
    entry.lastChangeAt = now;
}

function animate(now) {
    for (const entry of vehicleMarkers.values()) {
        const fraction = Math.min(1, Math.max(0, (now - entry.startedAt) / entry.duration));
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
        loadJson('vehicles.json').then(readBases),
    ]);
    drawZones();
    drawBases();
    document.dispatchEvent(new Event('configuration-loaded'));
    requestAnimationFrame(animate);
    grid.zones.forEach(pollZoneLoop);
}

start().catch((error) => {
    document.getElementById('map').textContent = `Failed to load configuration: ${error.message}`;
});