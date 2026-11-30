'use strict';

// finestra di automazione dei casi di test

const scenarioZoneSelect = document.getElementById('scenarios-zone');
const scenarioButtons = document.querySelectorAll('#scenarios button');
const FAR_EDGE_MARGIN = 0.1; // le emergenze distano almeno il 10% dai bordi della zona
const SCENARIOS = {saturation: runSaturation, duplicate: runDuplicate, diversion: runDiversion}; // mappa degli scenari (collegata ai bottoni del file html)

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

// invia una segnalazione di emergenza
async function sendReport(zone, type, position, answers) {
    const response = await postEmergency(zone, {type, lat: position.lat, lon: position.lon, answers});
    if (response.status !== HTTP_CREATED && response.status !== HTTP_OK) {
        throw new ReportError('A scenario report was not accepted.');
    }
}

// genera due segnalazioni diverse nello stesso punto della mappa
async function runDuplicate(zone) {
    const center = zoneCenter(zone);
    await sendReport(zone, 'ASSAULT', center, {peopleInvolved: 'TWO', injuries: 'NO'});
    await sendReport(zone, 'ASSAULT', center, {peopleInvolved: 'TWO', injuries: 'YES'});
}

// calcola il punto geografico centrale di una zona
function zoneCenter(zone) {
    const [[south, west], [north, east]] = zoneBounds(zone);
    return {lat: (south + north) / 2, lon: (west + east) / 2};
}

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

async function runScenario(name) {
    const zone = grid.zones.find((z) => z.id === scenarioZoneSelect.value);
    scenarioButtons.forEach((button) => {
        button.disabled = true; // disabilita tutti gli altri pulsanti di scenario
    });
    setStatus('Running scenario…', false);
    try {
        await SCENARIOS[name](zone); // attende il completamento della funzione
        setStatus('Scenario sent.', false);
    } catch (error) {
        if (!(error instanceof ReportError)) {
            console.error(error);
        }
        setStatus(error instanceof ReportError ? error.message : 'Unable to run the scenario. Please try again.', true);
    } finally {
        scenarioButtons.forEach((button) => {
            button.disabled = false; // riabilita tutti gli altri pulsanti di scenario
        });
    }
}

scenarioButtons.forEach((button) => button.addEventListener('click', () => runScenario(button.dataset.scenario)));
// carica le zone del menu a tendina della finestra scenarios (solo dopo che le zone sono state caricate da map.js)
document.addEventListener('configuration-loaded', () => {
    scenarioZoneSelect.replaceChildren(...grid.zones.map((zone) => new Option(zone.id, zone.id)));
});

