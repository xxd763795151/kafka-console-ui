export interface TokenRow {
  tokenId: string;
  owner: string;
  requester: string | null;
  renewers: string[];
  issueTimestamp: number;
  expiryTimestamp: number;
  maxTimestamp: number;
}
