package integration.testkit;

import communication.contractnet.CallForProposal;
import communication.contractnet.ContractNetNodeClient;
import communication.contractnet.ContractResolution;
import communication.contractnet.ProposalSubmission;
import domain.zone.ZoneId;
import io.vertx.core.Future;
import io.vertx.core.Vertx;

import java.util.*;

public class FakeContractNetNodeClient extends ContractNetNodeClient {

    private static final int UNUSED_TIMEOUT_MS = 1;
    private List<ProposalSubmission> proposals = List.of();
    private final Set<ZoneId> failingContractors = new HashSet<>();
    private final Map<ZoneId, ContractResolution> resolutions = new LinkedHashMap<>();

    public FakeContractNetNodeClient(Vertx vertx) {
        super(vertx, zoneId -> "unused", UNUSED_TIMEOUT_MS);
    }

    public void respondWith(ProposalSubmission... submissions) {
        proposals = List.of(submissions);
    }

    public void failResolutionsTo(ZoneId contractorId) {
        failingContractors.add(contractorId);
    }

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