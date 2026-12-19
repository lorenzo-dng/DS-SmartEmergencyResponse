'use strict';

const scenarioZoneSelect = document.getElementById('scenarios-zone');
const scenarioButtons = document.querySelectorAll('#scenarios button');
const FAR_EDGE_MARGIN = 0.1;
const SCENARIOS = {diversion: runDiversion, saturation: runSaturation};
const scenariosStatus = document.getElementById('scenarios-status');

async function runDiversion(zone) {
    const [[south, west], [north, east]] = zoneBounds(zone);
    const base = bases.find((b) => b.zoneId === zone.id && b.category === 'POLICE');
    if (!base) {
        throw new ReportError(`${zone.id} has no patrols.`);
    }
    const farLat = base.lat < (south + north) / 2 ? north - (north - south) * FAR_EDGE_MARGIN : south + (north - south) * FAR_EDGE_MARGIN;
    for (let i = 1; i <= base.total; i++) {
        const lon = west + ((east - west) * i) / (base.total + 1);
        await sendReport(zone, 'ASSAULT', {lat: farLat, lon}, {peopleInvolved: 'TWO', injuries: 'NO'});
    }
    const farLon = base.lon < (west + east) / 2 ? east - (east - west) * FAR_EDGE_MARGIN : west + (east - west) * FAR_EDGE_MARGIN;
    await sendReport(zone, 'ASSAULT', {lat: base.lat, lon: farLon}, {peopleInvolved: 'TWO', injuries: 'YES'});
}

async function sendReport(zone, type, position, answers) {
    const response = await postEmergency(zone, {type, lat: position.lat, lon: position.lon, answers});
    if (response.status !== HTTP_CREATED && response.status !== HTTP_OK) {
        throw new ReportError('A scenario report was not accepted.');
    }
}

async function runSaturation(zone) {
    const [[south, west], [north, east]] = zoneBounds(zone);
    const count = vehicleCount(zone, 'POLICE') + 1;
    for (let i = 1; i <= count; i++) {
        const lat = south + ((north - south) * i) / (count + 1);
        await sendReport(zone, 'ASSAULT', {lat, lon: (west + east) / 2}, {peopleInvolved: 'TWO', injuries: 'NO'});
    }
}

function vehicleCount(zone, category) {
    const base = bases.find((b) => b.zoneId === zone.id && b.category === category);
    return base ? base.total : 0;
}

async function runScenario(name) {
    const zone = grid.zones.find((z) => z.id === scenarioZoneSelect.value);
    scenarioButtons.forEach((button) => {
        button.disabled = true;
    });
    setScenarioStatus('Running scenario…');
    try {
        await SCENARIOS[name](zone);
        setScenarioStatus('Scenario sent.', 'success');
    } catch (error) {
        if (!(error instanceof ReportError)) {
            console.error(error);
        }
        setScenarioStatus(error instanceof ReportError ? error.message : 'Unable to run the scenario. Please try again.', 'error');
    } finally {
        scenarioButtons.forEach((button) => {
            button.disabled = false;
        });
    }
}

function setScenarioStatus(message, outcome) {
    document.dispatchEvent(new CustomEvent('status-updated', {detail: {source: 'scenarios'}}));
    scenariosStatus.textContent = message;
    scenariosStatus.className = outcome ? `status ${outcome}` : 'status';
}

document.addEventListener('status-updated', (event) => {
    if (event.detail?.source !== 'scenarios') {
        scenariosStatus.textContent = '';
        scenariosStatus.className = 'status';
    }
});

scenarioButtons.forEach((button) => button.addEventListener('click', () => runScenario(button.dataset.scenario)));

document.addEventListener('configuration-loaded', () => {
    scenarioZoneSelect.replaceChildren(...grid.zones.map((zone) => new Option(zone.id, zone.id)));
});