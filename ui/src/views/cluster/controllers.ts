import type { Quorum } from './quorum';

export interface RegisteredController {
  id: number;
  address: string;
  active: boolean;
  inVoters: boolean;
  inObservers: boolean;
}

export interface ControllerSnapshot {
  clusterId: string;
  activeControllerId: number;
  metadataVersion: string | null;
  metadataVersionLevel: number | null;
  metadataVersionSupported: boolean;
  kraftVersion: number;
  controllerListAvailable: boolean;
  controllerListNote: string | null;
  controllers: RegisteredController[];
  quorum: Quorum | null;
}

export interface UnregisterControllerPlan {
  planId: string;
  clusterId: string;
  controllerId: number;
  address: string | null;
  metadataVersion: string;
  metadataVersionLevel: number;
  kraftVersion: number;
  activeControllerId: number;
  controllerListAvailable: boolean;
  controllerListNote: string | null;
  registrationConfirmed: boolean;
  inVoters: boolean;
  inObservers: boolean;
  lastFetchTimestamp: number | null;
  likelyRunning: boolean;
  brokerState: 'ONLINE' | 'FENCED' | null;
  riskConfirmationRequired: boolean;
  warnings: string[];
}

export interface UnregisterControllerReport {
  controllerId: number;
  address: string | null;
  accepted: boolean;
  error: string | null;
  readback: ControllerSnapshot | null;
  controllerUnregistered: boolean;
  targetActive: boolean;
  readbackError: string | null;
}

const INT_ID = /^(0|[1-9][0-9]{0,9})$/;
const MAX_INT = 2147483647;

export function validateControllerId(value: string): string | null {
  if (!value) {
    return '请填写 Controller ID';
  }
  if (!INT_ID.test(value) || Number(value) > MAX_INT) {
    return 'Controller ID 须为非负整数';
  }
  return null;
}

export function matchUnregisteredController(
  readback: ControllerSnapshot | null,
  controllerId: number,
): { unregistered: boolean; targetActive: boolean; verifiable: boolean } {
  if (!readback) {
    return { unregistered: false, targetActive: false, verifiable: false };
  }
  const targetActive = readback.activeControllerId === controllerId;
  if (!readback.controllerListAvailable) {
    return { unregistered: false, targetActive, verifiable: false };
  }
  const present = readback.controllers.some(c => c.id === controllerId);
  return { unregistered: !present, targetActive, verifiable: true };
}
