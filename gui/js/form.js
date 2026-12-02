'use strict';

// form di invio segnalazioni delle emergenze

const GEOCODER_URL = 'https://nominatim.openstreetmap.org/search';
const GEOCODER_LANGUAGE = 'it';
const HTTP_OK = 200; // emergenza già aperta: la segnalazione è una seconda osservazione
const HTTP_CREATED = 201; // nuova emergenza registrata
const NO_SELECTION = ''; // valore del segnaposto dei menu a tendina
const formElement = document.getElementById('form');
const typeSelect = document.getElementById('form-type');
const questionsContainer = document.getElementById('form-questions');
const addressInput = document.getElementById('form-address');
const submitButton = formElement.querySelector('button[type="submit"]');
const formStatus = document.getElementById('form-status');
const FORM_DATA_URL = 'form.json';
const ANSWERS_REFERENCE = 'answers'; // valore di "options" che rimanda all'insieme condiviso delle risposte
let formData; // contenuto di form.json: { answers, emergencies }

// errore con un messaggio adatto a essere mostrato all'utente (gli altri errori vanno solo nella console)
class ReportError extends Error {}

// restituisce le risposte yes / no / don't know oppure direttamente l'oggetto passato come parametro (quando le risposte non sono yes / no / don't know)
function resolveOptions(options) {
    return options === ANSWERS_REFERENCE ? formData.answers : options;
}

// mostra dinamicamente le domande in base all'emergenza selezionata
function renderQuestions() {
    const form = formData.emergencies[typeSelect.value];
    const questions = form ? form.questions : [];
    questionsContainer.replaceChildren(...questions.map((q) => labelled(q.text, createSelect(questionId(q), resolveOptions(q.options)))));
}

function questionId(question) {
    return `form-question-${question.key}`;
}

// crea un elemento menu a tendina dinamico (con le opzione passate come parametro - passato in html)
function createSelect(id, options) {
    const select = document.createElement('select');
    select.id = id;
    select.required = true;
    select.append(new Option('Select…', NO_SELECTION));
    for (const [value, label] of Object.entries(options)) {
        select.append(new Option(label, value));
    }
    return select;
}

// crea un label dinamico (passato in html)
function labelled(text, control) {
    const label = document.createElement('label');
    label.append(text, control);
    return label;
}

// invia la segnalazione dell'emergenza
async function submitForm(event) {
    event.preventDefault();
    const type = typeSelect.value;
    submitButton.disabled = true;
    setFormStatus('Sending…');
    try {
        const position = await geocode(addressInput.value.trim());
        const zone = zoneAt(position);
        const response = await postEmergency(zone, {type, lat: position.lat, lon: position.lon, answers: readAnswers(type)});
        setFormStatus(describeOutcome(zone, response.status), 'success');
        addressInput.value = ''; // tipo e risposte restano, per ripetere rapidamente la segnalazione
    } catch (error) {
        if (!(error instanceof ReportError)) {
            console.error(error);
        }
        setFormStatus(error instanceof ReportError ? error.message : 'Unable to send the report. Please try again.', 'error');
    } finally {
        submitButton.disabled = false;
    }
}

// mostra un messaggio nel paragrafo indicato; esito: 'success', 'error' oppure niente (messaggio informativo)
function setFormStatus(message, outcome) {
    document.dispatchEvent(new CustomEvent('status-updated', { detail: { source: 'form' } }));
    formStatus.textContent = message;
    formStatus.className = outcome ? `status ${outcome}` : 'status';
}

document.addEventListener('status-updated', (event) => {
    if (event.detail?.source !== 'form') {
        formStatus.textContent = '';
        formStatus.className = 'status';
    }
});

// cerca l'indirizzo inserito con Nominatim, limitando la ricerca all'area della mappa
async function geocode(address) {
    const params = new URLSearchParams({q: address, format: 'json', limit: '1', 'accept-language': GEOCODER_LANGUAGE, viewbox: `${grid.mapLonMin},${grid.mapLatMax},${grid.mapLonMax},${grid.mapLatMin}`, bounded: '1'});
    let results;
    try {
        const response = await fetch(`${GEOCODER_URL}?${params}`);
        if (!response.ok) {
            throw new Error(`HTTP ${response.status}`); // l'eccezione viene lanciata per saltare direttamente al blocco catch
        }
        results = await response.json();
    } catch (error) {
        console.error(error);
        throw new ReportError('The address search service is not responding. Please try again shortly.');
    }
    if (results.length === 0) {
        throw new ReportError('Address not found within the area covered by the map.');
    }
    return {lat: Number(results[0].lat), lon: Number(results[0].lon)};
}

// trova la zona corrispondenza alle coordinate
function zoneAt(position) {
    const cellHeight = (grid.mapLatMax - grid.mapLatMin) / grid.rows;
    const cellWidth = (grid.mapLonMax - grid.mapLonMin) / grid.cols;
    const row = Math.min(grid.rows - 1, Math.floor((position.lat - grid.mapLatMin) / cellHeight));
    const col = Math.min(grid.cols - 1, Math.floor((position.lon - grid.mapLonMin) / cellWidth));
    const zone = grid.zones.find((z) => z.row === row && z.col === col);
    if (!zone || row < 0 || col < 0) {
        throw new ReportError('The address is outside the area covered by the system.');
    }
    return zone;
}

// invia la richiesta di creazione dell'emergenza
async function postEmergency(zone, report) {
    try {
        return await fetch(`${API_PREFIX}/${zone.id}/emergencies`, {
            method: 'POST',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify(report),
        });
    } catch (error) {
        console.error(error);
        throw new ReportError('The zone node is not responding. Please try again shortly.');
    }
}

// legge le rispose date per la segnalazione
function readAnswers(type) {
    return Object.fromEntries(formData.emergencies[type].questions.map((q) => [q.key, document.getElementById(questionId(q)).value]));
}

// traduce il codice di stato http ricevuto in un testo
function describeOutcome(zone, status) {
    if (status === HTTP_CREATED) {
        return `Report registered (${zone.id}).`;
    }
    if (status === HTTP_OK) {
        return `A similar emergency already exists nearby: the report was added to the existing one (${zone.id}).`;
    }
    throw new ReportError('The report was not accepted. Try again.');
}

// legge il file form.json
async function loadFormData() {
    const response = await fetch(FORM_DATA_URL);
    if (!response.ok) {
        throw new Error(`${FORM_DATA_URL}: HTTP ${response.status}`);
    }
    formData = await response.json();
}

// scorre tutte le emergenze del file per popolare il menu a tendina
function populateTypes() {
    typeSelect.append(new Option('Select…', NO_SELECTION));
    for (const [type, form] of Object.entries(formData.emergencies)) {
        typeSelect.append(new Option(form.label, type));
    }
}

typeSelect.addEventListener('change', renderQuestions);
formElement.addEventListener('submit', submitForm);
loadFormData().then(populateTypes).catch((error) => {
    console.error(error);
    setFormStatus('Unable to load the form.', 'error');
});