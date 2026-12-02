'use strict';

// finestra di automazione dei casi di test

const scenarioZoneSelect = document.getElementById('scenarios-zone');
const scenarioButtons = document.querySelectorAll('#scenarios button');
const FAR_EDGE_MARGIN = 0.1; // le emergenze distano almeno il 10% dai bordi della zona
const SCENARIOS = {diversion: runDiversion, saturation: runSaturation}; // mappa degli scenari (collegata ai bottoni del file html)
const scenariosStatus = document.getElementById('scenarios-status');

// dirottamento: tutte le pattuglie partono per emergenze con gravità LOW, poi viene generata un'emergenza con gravità HIGH
async function runDiversion(zone) {
    const [[south, west], [north, east]] = zoneBounds(zone);
    const base = bases.find((b) => b.zoneId === zone.id && b.category === 'POLICE');
    if (!base) {
        throw new ReportError(`${zone.id} has no patrols.`);
    }
    const farLat = base.lat < (south + north) / 2 ? north - (north - south) * FAR_EDGE_MARGIN : south + (north - south) * FAR_EDGE_MARGIN;
    for (let i = 1; i <= base.total; i++) {
        const lon = west + ((east - west) * i) / (base.total + 1); // distribuite lungo la zona, distanti tra loro in modo che non vengano considerate come duplicate
        await sendReport(zone, 'ASSAULT', {lat: farLat, lon}, {peopleInvolved: 'TWO', injuries: 'NO'}); // segnala le emergenze
    }
    const farLon = base.lon < (west + east) / 2 ? east - (east - west) * FAR_EDGE_MARGIN : west + (east - west) * FAR_EDGE_MARGIN; // dal lato opposto della zona rispetto alla base
    await sendReport(zone, 'ASSAULT', {lat: base.lat, lon: farLon}, {peopleInvolved: 'TWO', injuries: 'YES'}); // segnala un'emergenza a gravità alta
}

// invia una segnalazione di emergenza
async function sendReport(zone, type, position, answers) {
    const response = await postEmergency(zone, {type, lat: position.lat, lon: position.lon, answers});
    if (response.status !== HTTP_CREATED && response.status !== HTTP_OK) {
        throw new ReportError('A scenario report was not accepted.');
    }
}

// genera tante segnalazioni (con gravità LOW e che richiedono una pattuglia) quante sono le pattuglie della zona più una
async function runSaturation(zone) {
    const [[south, west], [north, east]] = zoneBounds(zone);
    const count = vehicleCount(zone, 'POLICE') + 1;
    for (let i = 1; i <= count; i++) {
        const lat = south + ((north - south) * i) / (count + 1); // lungo una linea nord-sud
        await sendReport(zone, 'ASSAULT', {lat, lon: (west + east) / 2}, {peopleInvolved: 'TWO', injuries: 'NO'});
    }
}

// restituisce il numero totale di veicoli di una categoria in una zona
function vehicleCount(zone, category) {
    const base = bases.find((b) => b.zoneId === zone.id && b.category === category);
    return base ? base.total : 0;
}

async function runScenario(name) {
    const zone = grid.zones.find((z) => z.id === scenarioZoneSelect.value);
    scenarioButtons.forEach((button) => {
        button.disabled = true; // disabilita tutti gli altri pulsanti di scenario
    });
    setScenarioStatus('Running scenario…');
    try {
        await SCENARIOS[name](zone); // attende il completamento della funzione
        setScenarioStatus('Scenario sent.', 'success');
    } catch (error) {
        if (!(error instanceof ReportError)) {
            console.error(error);
        }
        setScenarioStatus(error instanceof ReportError ? error.message : 'Unable to run the scenario. Please try again.', 'error');
    } finally {
        scenarioButtons.forEach((button) => {
            button.disabled = false; // riabilita tutti gli altri pulsanti di scenario
        });
    }
}

// mostra un messaggio nel paragrafo indicato; esito: 'success', 'error' oppure niente (messaggio informativo)
function setScenarioStatus(message, outcome) {
    document.dispatchEvent(new CustomEvent('status-updated', { detail: { source: 'scenarios' } }));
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
// carica le zone del menu a tendina della finestra scenarios (solo dopo che le zone sono state caricate da map.js)
document.addEventListener('configuration-loaded', () => {
    scenarioZoneSelect.replaceChildren(...grid.zones.map((zone) => new Option(zone.id, zone.id)));
});