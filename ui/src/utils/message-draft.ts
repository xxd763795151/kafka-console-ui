export interface MessageHeader {
  key: string;
  value: string | null;
  base64?: string | null;
}

export interface MessageDetail {
  topic: string;
  partition: number;
  offset: number;
  timestamp: number;
  timestampType: string;
  headers: MessageHeader[];
  key: unknown;
  value: unknown;
  keyText?: string;
  valueText?: string;
  textEditable: boolean;
}

interface HeaderRow {
  headerKey: string;
  headerValue: string;
  nullValue: boolean;
  preserveEmpty?: boolean;
}

export interface MessageDraft {
  topic?: string;
  partition: number;
  key: string;
  nullKey: boolean;
  body: string;
  tombstone: boolean;
  headers: HeaderRow[];
  num: number;
  sync: boolean;
}

export function emptyHeader(): HeaderRow {
  return { headerKey: "", headerValue: "", nullValue: false };
}

export function newDraft(): MessageDraft {
  return {
    partition: -1, key: "", nullKey: false, body: "", tombstone: false,
    headers: [emptyHeader()], num: 1, sync: false,
  };
}

export function editDraft(detail: MessageDetail): MessageDraft | undefined {
  if (!detail.textEditable || typeof detail.value !== "string" ||
      (detail.key !== null && typeof detail.key !== "string")) {
    return undefined;
  }
  return {
    ...newDraft(),
    topic: detail.topic,
    partition: detail.partition,
    key: typeof detail.key === "string" ? detail.key : "",
    nullKey: detail.key === null,
    body: detail.value,
    headers: detail.headers.map(({ key, value }) => ({
      headerKey: key, headerValue: value ?? "", nullValue: value === null,
      preserveEmpty: key === "" && !value,
    })),
    sync: true,
  };
}

export function sendPayload(draft: MessageDraft) {
  return {
    topic: draft.topic,
    partition: draft.partition,
    key: draft.nullKey ? null : draft.key,
    body: draft.tombstone ? null : draft.body,
    tombstone: draft.tombstone,
    num: draft.num,
    sync: draft.sync,
    headers: draft.headers
      .filter(h => h.preserveEmpty || h.headerKey !== "" || (!h.nullValue && h.headerValue !== ""))
      .map(h => ({
        headerKey: h.headerKey,
        headerValue: h.nullValue ? null : h.headerValue,
        ...(h.preserveEmpty && { preserveEmpty: true }),
      })),
  };
}
