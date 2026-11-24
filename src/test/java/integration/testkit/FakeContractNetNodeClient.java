package integration.testkit;

import communication.NeighborHealth;
import communication.contractnet.CallForProposal;
import communication.contractnet.ContractNetNodeClient;
import communication.contractnet.ContractResolution;
import communication.contractnet.ProposalSubmission;
import domain.zone.ZoneId;
import io.vertx.core.Future;
import io.vertx.core.Vertx;

import java.util.*;

// simula un ContractNetNodeClient che non usa la rete
public class FakeContractNetNodeClient extends ContractNetNodeClient {

    private static final int UNUSED_TIMEOUT_MS = 1; // il client vero non viene mai usato: il valore serve solo al costruttore
    private List<ProposalSubmission> proposals = List.of();
    private final Set<ZoneId> failingContractors = new HashSet<>();
    private final Map<ZoneId, ContractResolution> resolutions = new LinkedHashMap<>();

    public FakeContractNetNodeClient(Vertx vertx) {
        super(vertx, zoneId -> "unused", new NeighborHealth(Set.of()), UNUSED_TIMEOUT_MS);
    }

    // proposte che i vicini restituiranno a ogni CallForProposal
    public void respondWith(ProposalSubmission... submissions) {
        proposals = List.of(submissions);
    }

    // l'invio della conferma a questo contractor fallisce (come se fosse irraggiungibile)
    public void failResolutionsTo(ZoneId contractorId) {
        failingContractors.add(contractorId);
    }

    // conferme inviate per i veicoli
    public Map<ZoneId, ContractResolution> resolutions() {
        return Collections.unmodifiableMap(resolutions);
    }

    @Override
    public Future<List<ProposalSubmission>> callForProposals(CallForProposal cfp, Set<ZoneId> neighbors) {
        return Future.succeededFuture(proposals);
    }

    @Override
    public Future<Void> sendResolution(ContractResolution resolution, ZoneId contractorId) {
        resolutions.put(contractorId, resolution);
        if (failingContractors.contains(contractorId)) {
            return Future.failedFuture("Contractor unreachable: " + contractorId.value());
        }
        return Future.succeededFuture();
    }
}