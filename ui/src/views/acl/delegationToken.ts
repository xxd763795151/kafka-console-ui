import dayjs from 'dayjs';

export interface TokenRow {
  tokenId: string;
  owner: string;
  requester: string | null;
  renewers: string[];
  issueTimestamp: number;
  expiryTimestamp: number;
  maxTimestamp: number;
}

export function tokenTarget(connectionId: string, token: TokenRow) {
  const { tokenId, owner, issueTimestamp, expiryTimestamp, maxTimestamp } = token;
  return { connectionId, tokenId, owner, issueTimestamp, expiryTimestamp, maxTimestamp };
}

export const formatTokenTime = (ms: number) => dayjs(ms).format('YYYY-MM-DD HH:mm:ss.SSS');

export function validTokenDuration(value: string) {
  return value === '' || (/^\d+$/.test(value) && BigInt(value) > 0n && BigInt(value) <= 9223372036854775807n);
}
