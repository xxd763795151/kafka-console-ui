import { test } from "node:test";
import assert from "node:assert/strict";
import { formatMessageJson, jsonTokens } from "../src/utils/format-message.ts";
import { editDraft, emptyHeader, newDraft, sendPayload } from "../src/utils/message-draft.ts";

const body = '  {"id":9007199254740993,"id":-1.20e+10,"text":"<script>\\"","a":[null,false,{}]}\r\n';
const detail = {
  topic: "orders", partition: 1, textEditable: true, key: null, value: body,
  headers: [null, "", "null"].map(value => ({ key: "dup", value })),
};

test("JSON formatting and highlighting preserve raw tokens and the edit source", () => {
  const formatted = formatMessageJson(body);
  assert.ok(formatted.includes('"id": 9007199254740993,\n  "id": -1.20e+10'));
  const parts = jsonTokens(formatted);
  assert.equal(parts.map(p => p.text).join(""), formatted);
  assert.equal(parts.filter(p => p.type === "property" && p.text === '"id"').length, 2);
  assert.equal(formatMessageJson("{broken"), undefined);
  assert.equal(editDraft(detail).body, body);
  const large = formatMessageJson(JSON.stringify(Array(5000).fill(123)));
  assert.equal(jsonTokens(large).map(p => p.text).join(""), large);
});

test("editing preserves nulls, whitespace, duplicate headers and real empty headers", () => {
  const draft = editDraft({ ...detail, headers: [...detail.headers, { key: "", value: "" }] });
  draft.headers.push(emptyHeader());
  const payload = sendPayload(draft);
  assert.equal(payload.topic, "orders");
  assert.equal(payload.partition, 1);
  assert.equal(payload.key, null);
  assert.equal(payload.body, body);
  assert.deepEqual(payload.headers, [
    { headerKey: "dup", headerValue: null },
    { headerKey: "dup", headerValue: "" },
    { headerKey: "dup", headerValue: "null" },
    { headerKey: "", headerValue: "", preserveEmpty: true },
  ]);
  assert.equal(detail.headers.length, 3);
  assert.equal(editDraft({ ...detail, textEditable: false }), undefined);
  assert.equal(editDraft({ ...detail, value: null }), undefined);
  assert.equal(editDraft({ ...detail, key: 123 }), undefined);
});

test("tombstone requires an explicit selection and leaves text intact", () => {
  const draft = newDraft();
  assert.equal(sendPayload(draft).key, "");
  assert.equal(sendPayload(draft).body, "");
  assert.deepEqual(sendPayload(draft).headers, []);
  draft.key = " 键 ";
  draft.body = "null";
  draft.tombstone = true;
  const pending = sendPayload(draft);
  draft.tombstone = false;
  assert.equal(pending.key, " 键 ");
  assert.equal(pending.body, null);
  assert.equal(sendPayload(draft).body, "null");
});
