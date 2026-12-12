export interface TopicConfigEntry {
  name: string;
  value: string;
  source: string;
  readOnly: boolean;
  inheritedValue?: string;
}

export const thresholds = [
  { key: 'lagMs', unit: 'ms', label: '时间', name: 'remote.copy.lag.ms' },
  { key: 'lagBytes', unit: 'bytes', label: '字节数', name: 'remote.copy.lag.bytes' },
] as const;

export function isCopyLag(name: string) {
  return thresholds.some(field => field.name === name);
}

export function resetPrompt(entry: TopicConfigEntry) {
  const value = entry.inheritedValue == null ? '集群默认值' : `集群默认值 ${entry.inheritedValue}`;
  return `将 ${entry.name} 恢复为${value}？`;
}

export function localLimit(entries: Map<string, TopicConfigEntry>, unit: string) {
  const local = entries.get('local.retention.' + unit)?.value;
  return local === '-2' ? entries.get('retention.' + unit)?.value : local;
}

export function lagError(value: string, limit: string | undefined) {
  if (!/^(?:-1|\d+)$/.test(value) || BigInt(value) > BigInt('9223372036854775807')) {
    return '请输入 -1 到 9223372036854775807 之间的整数';
  }
  if (limit != null && BigInt(limit) >= 0 && BigInt(value) > BigInt(limit)) {
    return '不能超过本地保留上限 ' + limit;
  }
  return '';
}
