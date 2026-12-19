import { test } from "node:test";
import assert from "node:assert/strict";
import { encodeSummaries } from "../src/utils/message-export.ts";

const record = {
  topic: "orders", partition: 2, offset: 18, timestamp: 1780000000000,
  keyPreview: '中文,"Key"\r\n第二行', keyTruncated: true, keySize: 300, valueSize: -1,
};
const rows = Array.from({ length: 27 }, (_, offset) => ({
  ...record, offset, key: "full-key", value: "private-body", headers: ["not-in-summary"],
}));

test("JSON exports every loaded summary across pages, with an explicit field list", () => {
  const items = JSON.parse(encodeSummaries(rows, "json"));
  assert.equal(items.length, 27);
  assert.deepEqual(items[18], record);
  assert.deepEqual(JSON.parse(encodeSummaries([{ ...record, keyPreview: null }], "json"))[0].keyPreview, null);
});

test("CSV escapes quotes, commas and line breaks, preserves sizes and omits extra fields", () => {
  const csv = encodeSummaries(rows, "csv");
  assert.ok(csv.startsWith("\uFEFFtopic,partition,offset,timestamp,keyPreview,keyTruncated,keySize,valueSize\r\n"));
  assert.ok(csv.includes('"orders","2","18","1780000000000","中文,""Key""\r\n第二行","true","300","-1"\r\n'));
  assert.equal(csv.match(/"orders"/g).length, 27);
  assert.doesNotMatch(csv, /full-key|private-body|not-in-summary/);
});

test("CSV treats spreadsheet formulas as text without changing JSON or the input", () => {
  for (const keyPreview of ["=1+2", " \t+3", "\n-42", "@SUM(A1)"]) {
    const input = [{ ...record, keyPreview }];
    assert.ok(encodeSummaries(input, "csv").includes('"\'' + keyPreview + '"'));
    assert.equal(JSON.parse(encodeSummaries(input, "json"))[0].keyPreview, keyPreview);
  }
});
