package io.github.xxd763795151.kcu.service;

import java.util.List;

public interface QuorumVoterService {
    record EndpointInput(String listener, String host, String port) {}

    record AddVoterPreviewRequest(String connectionId, String voterId, String directoryId,
                                  List<EndpointInput> endpoints) {}

    record ObserverMatch(String status, String logEndOffset, String lag, Long lastFetch, Long lastCaughtUp) {}

    record AddVoterPlan(String planId, String clusterId, int kraftVersion, int voterId, String directoryId,
                        List<String> endpoints, List<Integer> currentVoterIds, int currentVoterCount,
                        ObserverMatch observer, List<String> warnings) {}

    record AddVoterRequest(String connectionId, String planId, String confirmation) {}

    record AddVoterReport(int voterId, String directoryId, List<String> endpoints, boolean accepted,
                          String error, DiagnosticsService.Quorum readback, boolean voterPresent,
                          boolean directoryMatched, boolean endpointsMatched, String readbackError) {}

    record RemoveVoterPreviewRequest(String connectionId, String voterId, String directoryId) {}

    record RemoveVoterPlan(String planId, String clusterId, int kraftVersion, int voterId, String directoryId,
                           List<String> endpoints, boolean targetIsLeader, List<Integer> currentVoterIds,
                           List<Integer> remainingVoterIds, int currentVoterCount, int remainingVoterCount,
                           int currentFaultTolerance, int remainingFaultTolerance, List<String> warnings) {}

    record RemoveVoterRequest(String connectionId, String planId, String confirmation) {}

    record RemoveVoterReport(int voterId, String directoryId, boolean accepted, String error,
                             DiagnosticsService.Quorum readback, boolean voterRemoved,
                             boolean presentAsObserver, String readbackError) {}

    AddVoterPlan previewAddVoter(AddVoterPreviewRequest request);

    AddVoterReport addVoter(AddVoterRequest request);

    RemoveVoterPlan previewRemoveVoter(RemoveVoterPreviewRequest request);

    RemoveVoterReport removeVoter(RemoveVoterRequest request);

    DiagnosticsService.Quorum verifyQuorum(String connectionId, String clusterId);
}
