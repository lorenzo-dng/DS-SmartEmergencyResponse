package communication.contractnet;

import communication.common.HttpStatus;
import communication.common.Routes;
import domain.zone.ZoneId;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.ext.web.client.HttpResponse;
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

public class ContractNetNodeClient {

    private final WebClient webClient;
    private final Function<ZoneId, String> addressResolver;
    private final int timeoutMs;
    private static final Logger log = LoggerFactory.getLogger(ContractNetNodeClient.class);

    public ContractNetNodeClient(Vertx vertx, Function<ZoneId, String> addressResolver, int timeoutMs) {
        this.webClient = WebClient.create(vertx, new WebClientOptions().setConnectTimeout(timeoutMs));
        this.addressResolver = addressResolver;
        this.timeoutMs = timeoutMs;
    }

    public Future<List<ProposalSubmission>> callForProposals(CallForProposal cfp, Set<ZoneId> neighbors) {
        List<Future<Optional<ProposalSubmission>>> requests =
                neighbors.stream()
                        .map(neighborId -> requestProposal(neighborId, cfp))
                        .collect(Collectors.toList());
        return Future.join(requests)
                .recover(err -> Future.succeededFuture())
                .map(composite -> requests.stream()
                        .filter(Future::succeeded)
                        .map(Future::result)
                        .filter(Optional::isPresent)
                        .map(Optional::get)
                        .collect(Collectors.toList()));
    }

    private Future<Optional<ProposalSubmission>> requestProposal(ZoneId neighborId, CallForProposal cfp) {
        String address = addressResolver.apply(neighborId);
        log.info("CFP sent to zone {} for emergency {} ({} x {})", neighborId.value(), cfp.emergencyId().value(), cfp.requiredCount(), cfp.requiredVehicleCategory());
        return webClient.postAbs("http://" + address + Routes.CALL_FOR_PROPOSAL)
                .timeout(timeoutMs)
                .sendJsonObject(cfp.toJson())
                .compose(response -> readProposal(response, neighborId, cfp))
                .onFailure(err -> log.warn("No proposal from zone {} for emergency {}: {}", neighborId.value(), cfp.emergencyId().value(), err.getMessage()));
    }

    private Future<Optional<ProposalSubmission>> readProposal(HttpResponse<Buffer> response, ZoneId neighborId, CallForProposal cfp) {
        if (response.statusCode() == HttpStatus.OK) {
            ProposalSubmission proposal = ProposalSubmission.fromJson(response.bodyAsJsonObject());
            log.info("Proposal received from zone {} for emergency {}: {} vehicle(s), distances {}", neighborId.value(), cfp.emergencyId().value(), proposal.vehicleOffers().size(), distancesOf(proposal));
            return Future.succeededFuture(Optional.of(proposal));
        }
        if (response.statusCode() == HttpStatus.NO_CONTENT) {
            log.info("Zone {} has no vehicle to offer for emergency {}", neighborId.value(), cfp.emergencyId().value());
            return Future.succeededFuture(Optional.empty());
        }
        return Future.failedFuture("Unexpected status " + response.statusCode() + " from zone " + neighborId.value());
    }

    private static List<String> distancesOf(ProposalSubmission proposal) {
        return proposal.vehicleOffers().stream()
                .map(offer -> String.format(Locale.ROOT, "%.1f km", offer.distanceKm()))
                .toList();
    }

    public Future<Void> sendResolution(ContractResolution resolution, ZoneId contractorId) {
        String address = addressResolver.apply(contractorId);
        log.info("Resolution sent to zone {} for emergency {} ({}): {} vehicle(s) confirmed", contractorId.value(), resolution.emergencyId().value(), resolution.category(), resolution.confirmedVehicleIds().size());
        Future<Void> acknowledgement = webClient.postAbs("http://" + address + Routes.RESOLUTION).timeout(timeoutMs).sendJsonObject(resolution.toJson())
                .compose(response -> HttpStatus.isSuccess(response.statusCode()) ? Future.succeededFuture() : Future.failedFuture("Unexpected status " + response.statusCode() + " from zone " + contractorId.value() + " for the resolution"));
        return acknowledgement.onSuccess(v -> log.info("Resolution acknowledged by zone {} for emergency {}", contractorId.value(), resolution.emergencyId().value()));
    }
}