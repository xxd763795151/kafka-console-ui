const fields = [
  "topic", "partition", "offset", "timestamp", "keyPreview", "keyTruncated", "keySize", "valueSize",
] as const;

export interface MessageSummary {
  topic: string;
  partition: number;
  offset: number;
  timestamp: number;
  keyPreview: string | null;
  keyTruncated: boolean;
  keySize: number;
  valueSize: number;
}

function csvCell(value: MessageSummary[keyof MessageSummary]) {
  let text = String(value ?? "");
  // 表格软件可能将带前导空白的文本当成公式，数值字段继续使用原始数字。
  if (typeof value === "string" && /^\s*[=+\-@]/.test(text)) {
    text = "'" + text;
  }
  return '"' + text.replace(/"/g, '""') + '"';
}

export function encodeSummaries(rows: MessageSummary[], format: "json" | "csv") {
  if (format === "json") {
    return JSON.stringify(rows.map(row => Object.fromEntries(fields.map(key => [key, row[key]]))), null, 2);
  }
  const lines = rows.map(row => fields.map(key => csvCell(row[key])).join(","));
  return "\uFEFF" + [fields.join(","), ...lines].join("\r\n") + "\r\n";
}

export function downloadSummaries(rows: MessageSummary[], format: "json" | "csv") {
  const mime = format === "json" ? "application/json" : "text/csv";
  const file = new Blob([encodeSummaries(rows, format)], { type: mime + ";charset=utf-8" });
  const url = URL.createObjectURL(file);
  const link = document.createElement("a");
  link.href = url;
  link.download = "messages-" + Date.now() + "." + format;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
