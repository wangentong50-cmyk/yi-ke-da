package com.example.ykdsummer.ai.service;

/** Runs the same real-model probe from a frozen classpath while Maven builds the release separately. */
public final class RecoveryCapabilityStandalone {
    private RecoveryCapabilityStandalone() { }
    public static void main(String[] args) throws Exception {
        new RecoveryGatewayCapabilityTest().realModelsMustRepairOrRequestARevisionWithoutScriptedSuccess();
    }
}
