export interface Feature {
  name: string;
  finalizedMin: number | null;
  finalizedMax: number | null;
  supportedMin: number | null;
  supportedMax: number | null;
}

export interface Features { epoch: string | null; features: Feature[] }

export interface FeatureReport {
  results: { name: string; targetLevel: number; error: string | null }[];
  readback: Features | null;
  changed: string[] | null;
  readbackError: string | null;
  upgrade: { id: string; clusterId: string; error: null } | { id: null; clusterId: null; error: string } | null;
  submitted: boolean;
}

export function finalized(data: Features | null, name: string) {
  const row = data?.features.find(f => f.name === name);
  return row ? range(row.finalizedMin, row.finalizedMax) : data ? '未报告' : '—';
}

export function range(min: number | null, max: number | null) {
  return min == null || max == null ? '未报告' : min === max ? String(max) : `${min} – ${max}`;
}
