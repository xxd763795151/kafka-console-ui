package com.xuxd.kafka.console.service;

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

    AddVoterPlan previewAddVoter(AddVoterPreviewRequest request);

    AddVoterReport addVoter(AddVoterRequest request);

    DiagnosticsService.Quorum verifyQuorum(String connectionId, String clusterId);
}
