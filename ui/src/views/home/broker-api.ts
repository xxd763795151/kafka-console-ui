export interface BrokerApiVersion {
  brokerId: number;
  host: string;
  brokerVersion: string;
  supportNums: number;
  unSupportNums: number;
  versionInfo: string[];
  apiDetails?: ApiDetail[];
}

export interface ApiDetail {
  apiKey: number;
  name: string;
  minVersion: number | null;
  maxVersion: number | null;
  usableVersion: number | null;
  status: 'USABLE' | 'NOT_ADVERTISED' | 'NODE_TOO_OLD' | 'NODE_TOO_NEW' | 'UNKNOWN_API';
}
