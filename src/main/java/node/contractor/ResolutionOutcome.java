package node.contractor;

// esito dell'elaborazione di una ContractResolution da parte del contractor
public enum ResolutionOutcome {
    ACTIVATED, // la prenotazione esiste: i veicoli confermati sono attivati, gli altri sono stati rilasciati
    ALREADY_ACTIVATED, // tutti i veicoli confermati risultano già attivati (l'initiator rinvia la conferma se non riceve la risposta), oppure non ne è confermato nessuno
    EXPIRED // la prenotazione è scaduta: i veicoli sono già stati rilasciati
}