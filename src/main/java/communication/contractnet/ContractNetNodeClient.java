package communication.contractnet;

import communication.common.HttpStatus;
import communication.common.Routes;
import domain.zone.ZoneId;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

// initiator che comunica con i contractor adiacenti
public class ContractNetNodeClient {

    private final WebClient webClient; // contiene il client http
    private final Function<ZoneId, String> addressResolver; // riferimento al metodo addressFor in NodeConfig (zoneId -> stringa)
    private final int timeoutMs; // timeout che stabilisce quanto tempo aspettare una risposta
    private static final Logger log = LoggerFactory.getLogger(ContractNetNodeClient.class);

    public ContractNetNodeClient(Vertx vertx, Function<ZoneId, String> addressResolver, int timeoutMs) {
        this.webClient = WebClient.create(vertx, new WebClientOptions().setConnectTimeout(timeoutMs)); // crea il client
        this.addressResolver = addressResolver;
        this.timeoutMs = timeoutMs;
    }

    // (orchestrazione) invia la CallForProposal a tutti i vicini (in parallelo), e restituisce solo le proposte arrivate entro il timeout
    public Future<List<ProposalSubmission>> callForProposals(CallForProposal cfp, Set<ZoneId> neighbors) {
        List<Future<Optional<ProposalSubmission>>> requests =
                neighbors.stream() // trasforma il set dei vicini in uno stream (per poter eseguire le operazioni successive)
                        .map(neighborId -> requestProposal(neighborId, cfp)) // per ogni vicino, chiama il metodo
                        .collect(Collectors.toList()); // recupera tutte le risposte ricevute e le mette nella lista requests
        return Future.join(requests) // attende che tutte le future contenute in request (e generate dai vicini) siano state completate
                .recover(err -> Future.succeededFuture()) // gestisce un fallimento: quando un vicino non risponde si prosegue comunque, e il filtro successivo scarta le richieste fallite
                .map(composite -> requests.stream() // trasforma la lista requests in uno stream (per poter eseguire le operazioni successive)
                        .filter(Future::succeeded) // filtra solo le risposte ricevute con successo
                        .map(Future::result) // da ogni future, estrai il valore contenuto
                        .filter(Optional::isPresent)// dai valori estratti, filtra solo per gli optional diversi da 204
                        .map(Optional::get) // da ogni optional, estrae il valore contenuto
                        .collect(Collectors.toList())); // le mette in una lista (che verra restituita con la future)
    }

    // invia una richiesta (CallForProposal) a una zona vicina e recupera la risposta (ProposalSubmission)
    private Future<Optional<ProposalSubmission>> requestProposal(ZoneId neighborId, CallForProposal cfp) {
        String address = addressResolver.apply(neighborId); // recupera l'indirizzo della zona vicina (tramite il suo id)
        log.info("CFP sent to zone {} for emergency {} ({} x {})", neighborId.value(), cfp.emergencyId().value(), cfp.requiredCount(), cfp.requiredVehicleCategory());
        Future<Optional<ProposalSubmission>> request = webClient.postAbs("http://" + address + Routes.CALL_FOR_PROPOSAL).timeout(timeoutMs).sendJsonObject(cfp.toJson()) // invia una richiesta http POST alla zona vicina
                .compose(response -> { // se riceve la risposta
                    if (response.statusCode() == HttpStatus.OK) { // il contractor ha inviato una proposta
                        ProposalSubmission proposal = ProposalSubmission.fromJson(response.bodyAsJsonObject());
                        log.info("Proposal received from zone {} for emergency {}: {} vehicle(s), distances {}", neighborId.value(), cfp.emergencyId().value(), proposal.vehicleOffers().size(), proposal.vehicleOffers().stream().map(o -> String.format(Locale.ROOT, "%.1f km", o.distanceKm())).toList());
                        return Future.succeededFuture(Optional.of(proposal)); // restituisce un optional con la proposta
                    }
                    if (response.statusCode() == HttpStatus.NO_CONTENT) {
                        log.info("Zone {} has no vehicle to offer for emergency {}", neighborId.value(), cfp.emergencyId().value());
                        return Future.succeededFuture(Optional.empty()); // restituisce un optional empty, a indicare che la risposta è avvenuta con successo ma con codice 204
                    }
                    return Future.failedFuture("Unexpected status " + response.statusCode() + " from zone " + neighborId.value()); // qualunque altro codice è un fallimento: la proposta non viene considerata
                });
        return request.onFailure(err -> log.warn("No proposal from zone {} for emergency {}: {}", neighborId.value(), cfp.emergencyId().value(), err.getMessage()));
    }

    // invia l'esito conclusivo della negoziazione a un contractor
    public Future<Void> sendResolution(ContractResolution resolution, ZoneId contractorId) {
        String address = addressResolver.apply(contractorId);
        log.info("Resolution sent to zone {} for emergency {} ({}): {} vehicle(s) confirmed", contractorId.value(), resolution.emergencyId().value(), resolution.category(), resolution.confirmedVehicleIds().size());
        Future<Void> acknowledgement = webClient.postAbs("http://" + address + Routes.RESOLUTION).timeout(timeoutMs).sendJsonObject(resolution.toJson())
                .compose(response -> HttpStatus.isSuccess(response.statusCode()) ? Future.succeededFuture() : Future.failedFuture("Unexpected status " + response.statusCode() + " from zone " + contractorId.value() + " for the resolution"));
        return acknowledgement.onSuccess(v -> log.info("Resolution acknowledged by zone {} for emergency {}", contractorId.value(), resolution.emergencyId().value()));
    }
}