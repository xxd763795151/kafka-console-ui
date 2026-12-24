package io.github.xxd763795151.kcu.service;

import java.util.List;

public interface ControllerAdminService {
    record RegisteredController(int id, String address, boolean active, boolean inVoters, boolean inObservers) {}

    record ControllerSnapshot(String clusterId, int activeControllerId, String metadataVersion,
                              Integer metadataVersionLevel, boolean metadataVersionSupported,
                              int kraftVersion, boolean controllerListAvailable, String controllerListNote,
                              List<RegisteredController> controllers, DiagnosticsService.Quorum quorum) {}

    record UnregisterControllerPreviewRequest(String connectionId, String controllerId) {}

    record UnregisterControllerPlan(String planId, String clusterId, int controllerId, String address,
                                    String metadataVersion, int metadataVersionLevel, int kraftVersion,
                                    int activeControllerId, boolean controllerListAvailable, String controllerListNote,
                                    boolean registrationConfirmed, boolean inVoters, boolean inObservers,
                                    Long lastFetchTimestamp, boolean likelyRunning, String brokerState,
                                    boolean riskConfirmationRequired, List<String> warnings) {}

    record UnregisterControllerRequest(String connectionId, String planId, String confirmation,
                                       boolean acknowledgeRisk) {}

    record UnregisterControllerReport(int controllerId, String address, boolean accepted, String error,
                                      ControllerSnapshot readback, boolean controllerUnregistered,
                                      boolean targetActive, String readbackError) {}

    ControllerSnapshot registeredControllers(String connectionId);

    UnregisterControllerPlan previewUnregisterController(UnregisterControllerPreviewRequest request);

    UnregisterControllerReport unregisterController(UnregisterControllerRequest request);

    ControllerSnapshot verifyControllers(String connectionId, String clusterId);
}
