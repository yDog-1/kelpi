// Linux: node --test host/pi/kelpi-image-bridge.test.mjs
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { once } from "node:events";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { test } from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import { crc32, deflateSync } from "node:zlib";
import { createImageModel } from "./image-fixture-model.mjs";
import { launchImageFixture } from "./image-fixture-launch.mjs";
import { connect, identity } from "./image-fixture-wire.mjs";

const probe = readFileSync(new URL("../../docs/evidence/176/probe.py", import.meta.url), "utf8");
const png = probe.match(/^PIXEL = "([^"]+)"/m)[1];
const bridge = fileURLToPath(new URL("./kelpi-bridge.ts", import.meta.url));
const imageOptIn = "image-prompt-v1";

function syntheticPng({ width = 2, scanline = Buffer.from([0, 255, 0, 0, 0, 0, 255]), pack = deflateSync } = {}) {
  const header = Buffer.from([0, 0, 0, 2, 0, 0, 0, 1, 8, 2, 0, 0, 0]);
  header.writeUInt32BE(width);
  function chunk(name, data) {
    const bytes = Buffer.concat([Buffer.alloc(4), Buffer.from(name), data, Buffer.alloc(4)]);
    bytes.writeUInt32BE(data.length);
    bytes.writeUInt32BE(crc32(bytes.subarray(4, -4)), bytes.length - 4);
    return bytes;
  }
  return Buffer.concat([Buffer.from("89504e470d0a1a0a", "hex"), chunk("IHDR", header),
    chunk("IDAT", pack(scanline)), chunk("IEND", Buffer.alloc(0))]).toString("base64");
}

async function prepared(path, hello) {
  const wire = await connect(path);
  wire.send({ op: "image-prepare-v1", version: 4, terminal: hello.terminal,
    expected: hello.identity, attachPermit: hello.attachPermit });
  const reply = await wire.read();
  assert.equal(reply.kind, "image-prepared");
  assert.equal(reply.version, 4);
  assert.match(reply.confirmation, /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i);
  wire.confirmation = reply.confirmation;
  return wire;
}

function prompt(fields = {}) {
  return { op: "image-prompt-v1", version: 4, requestId: randomUUID(), token: randomUUID(),
    png, caption: "Synthetic image caption 日本語", ...fields };
}

test("installed bridge sends only the selected foreground Pi's confirmed PNG and caption", { timeout: 30000 }, async (t) => {
  const root = mkdtempSync(join(process.env.HOME, ".ki-test-"));
  const children = [];
  const dropReply = Promise.withResolvers();
  const lostArrived = Promise.withResolvers();
  const failureArrived = Promise.withResolvers();
  const failReply = Promise.withResolvers();
  const failureCaption = "Retryable failure fixture";
  const latestUser = (request) => request.messages.findLast((message) => message.role === "user");
  t.after(async () => {
    dropReply.resolve();
    failReply.resolve();
    try {
      await Promise.all(children.map((stop) => stop()));
    } finally {
      model.closeAllConnections();
      try {
        await new Promise((resolve, reject) => model.close(error =>
          error && error.code !== "ERR_SERVER_NOT_RUNNING" ? reject(error) : resolve()));
      } finally {
        rmSync(root, { recursive: true, force: true });
      }
    }
  });
  const requests = [];
  let unavailableResponses = 0;
  const model = createImageModel(async (request) => {
    requests.push(request);
    const body = JSON.stringify(request);
    if (body.includes("Dropped receipt")) {
      lostArrived.resolve();
      await dropReply.promise;
    }
    if (JSON.stringify(latestUser(request)?.content)?.includes(failureCaption)) {
      unavailableResponses++;
      failureArrived.resolve();
      await failReply.promise;
      return 503;
    }
  });
  const launch = await launchImageFixture({ root, model, children, identity });
  const start = (terminal, options) => launch(terminal, { bridge, imageOptIn, ...options });

  const a = await start("image-a");
  const b = await start("image-b");
  assert.notEqual(a.hello.identity.sessionId, b.hello.identity.sessionId);
  assert.equal(a.hello.terminal, "image-a");
  assert.equal(b.hello.terminal, "image-b");
  for (const { hello } of [a, b]) {
    assert.equal(hello.capabilities["image-prompt-v1"], "image-prompt-v1");
  }

  const unsupported = await start("unsupported", { model: "text-only" });
  const incompatible = await start("incompatible", { model: "wrong-api" });
  const ordinary = await start("ordinary", { imageOptIn: undefined });
  const wrongOptIn = await start("wrong-opt-in", { imageOptIn: "image-prompt-v2" });
  const noTerminal = await start("");
  for (const target of [unsupported, incompatible, ordinary, wrongOptIn, noTerminal]) {
    assert.equal(target.hello.capabilities["prompt-v4"], "prompt-v4");
    assert.equal(target.hello.capabilities["image-prompt-v1"], undefined);
    const wire = await connect(target.path);
    wire.send({ op: "image-prepare-v1", version: 4, terminal: target.hello.terminal,
      expected: target.hello.identity, attachPermit: target.hello.attachPermit });
    assert.equal((await wire.read()).kind, "error");
    wire.socket.destroy();
  }
  const stale = await prepared(a.path, await identity(a.path));
  await a.foreground(false);
  assert.equal((await identity(a.path)).capabilities["image-prompt-v1"], undefined);
  stale.send(prompt({ confirmation: stale.confirmation }));
  assert.equal((await stale.read()).kind, "error");
  stale.socket.destroy();
  await a.foreground(true);

  // A selection cannot be moved to another terminal or process, or skipped.
  for (const fields of [{ terminal: b.hello.terminal }, { expected: b.hello.identity },
    { attachPermit: b.hello.attachPermit }, { expected: { ...a.hello.identity, leafId: "other-leaf" } }]) {
    const wrong = await connect(a.path);
    wrong.send({ op: "image-prepare-v1", version: 4, terminal: a.hello.terminal,
      expected: a.hello.identity, attachPermit: a.hello.attachPermit, ...fields });
    assert.notEqual((await wrong.read()).kind, "image-prepared");
    wrong.socket.destroy();
  }
  const unprepared = await connect(a.path);
  unprepared.send(prompt({ confirmation: randomUUID() }));
  assert.notEqual((await unprepared.read()).kind, "accepted");
  unprepared.socket.destroy();

  // Cancellation and disconnect before the payload must not submit any image.
  const cancelled = await prepared(a.path, await identity(a.path));
  cancelled.send({ op: "image-cancel-v1", version: 4 });
  assert.deepEqual(await cancelled.read(), { kind: "image-canceled", version: 4 });
  cancelled.socket.destroy();
  const disconnected = await prepared(b.path, await identity(b.path));
  disconnected.socket.destroy();
  await delay(150);
  assert.equal(requests.length, 0);

  // The challenge belongs to this one socket; even a second preparation on A cannot use it.
  const firstSocket = await prepared(a.path, a.hello);
  const otherSocket = await prepared(a.path, a.hello);
  otherSocket.send(prompt({ confirmation: firstSocket.confirmation }));
  assert.deepEqual(await otherSocket.read(), { kind: "error", error: "invalid image input" });
  otherSocket.socket.destroy();
  firstSocket.socket.destroy();

  const badCrc = Buffer.from(png, "base64");
  badCrc[32] ^= 1;
  for (const fields of [
    { png: "" }, { png: png + "=" }, { png: badCrc.toString("base64") },
    { png: Buffer.from(png, "base64").subarray(0, -1).toString("base64") },
    { png: Buffer.alloc(40 * 1024 + 1).toString("base64") },
    { png: syntheticPng({ width: 1025 }) },
    { png: syntheticPng({ scanline: Buffer.alloc(10000) }) },
    { png: syntheticPng({ pack: data => Buffer.concat([deflateSync(data), Buffer.from([1])]) }) },
    { png: syntheticPng({ scanline: Buffer.from([5, 0, 0, 0, 0, 0, 0]) }) },
    { caption: "é".repeat(512) + "a" }, { caption: "\ud800" }, { caption: null },
  ]) {
    const invalid = await prepared(a.path, await identity(a.path));
    invalid.send(prompt({ confirmation: invalid.confirmation, ...fields }));
    assert.deepEqual(await invalid.read(), { kind: "error", error: "invalid image input" });
    invalid.socket.destroy();
  }
  assert.equal(requests.length, 0);

  async function commit(target, caption, selectedPng) {
    const wire = await prepared(target.path, await identity(target.path));
    const request = prompt({ confirmation: wire.confirmation, caption, png: selectedPng });
    wire.send(request);
    const accepted = await wire.read();
    assert.equal(accepted.kind, "accepted");
    assert.equal(accepted.version, 4);
    assert.equal(accepted.requestId, request.requestId);
    assert.equal(accepted.token, request.token);
    assert.equal(typeof accepted.userEntryId, "string");
    assert(accepted.userEntryId.length > 0);
    let response = "";
    let settled;
    while (true) {
      const event = await wire.read();
      assert.equal(event.version, 4);
      assert.equal(event.requestId, request.requestId);
      assert.equal(event.token, request.token);
      if (event.kind === "settled") { settled = event; break; }
      assert.equal(event.kind, "delta");
      response += event.text;
    }
    wire.socket.destroy();
    assert.equal(response, "Synthetic reply");
    assert.equal(settled.image.userEntryId, accepted.userEntryId);
    assert.equal(typeof settled.image.assistantEntryId, "string");
    assert(settled.image.assistantEntryId.length > 0);
    const history = await connect(target.path);
    history.send({ op: "history-v1", version: 4, expected: settled.settledIdentity, terminal: target.hello.terminal });
    const page = await history.read();
    history.socket.destroy();
    assert.equal(page.kind, "history");
    const user = page.entries.find((entry) => entry.id === settled.image.userEntryId);
    const assistant = page.entries.find((entry) => entry.id === settled.image.assistantEntryId);
    assert.equal(user?.message?.role, "user");
    assert.equal(assistant?.message?.role, "assistant");
    return request;
  }
  const oldHello = await identity(a.path);
  const oldSelection = await prepared(a.path, oldHello);
  assert.deepEqual((await identity(a.path)).identity, a.hello.identity);
  assert.deepEqual((await identity(b.path)).identity, b.hello.identity);
  const first = await commit(a, "画像".repeat(170) + "test", png);
  oldSelection.send(prompt({ confirmation: oldSelection.confirmation }));
  assert.equal((await oldSelection.read()).kind, "error");
  oldSelection.socket.destroy();
  const oldLeaf = await connect(a.path);
  oldLeaf.send({ op: "image-prepare-v1", version: 4, terminal: oldHello.terminal,
    expected: oldHello.identity, attachPermit: oldHello.attachPermit });
  assert.equal((await oldLeaf.read()).kind, "error");
  oldLeaf.socket.destroy();
  const second = await commit(b, undefined, syntheticPng());
  assert.equal(requests.length, 2);
  for (const [index, request] of [first, second].entries()) {
    const messages = requests[index].messages.filter((message) => message.role === "user");
    assert.equal(messages.length, 1);
    assert.deepEqual(messages[0].content, [
      ...(request.caption ? [{ type: "text", text: request.caption }] : []),
      { type: "image_url", image_url: { url: `data:image/png;base64,${request.png}` } },
    ]);
  }

  const lost = await prepared(a.path, await identity(a.path));
  const lostRequest = prompt({ confirmation: lost.confirmation, caption: "Dropped receipt" });
  lost.send(lostRequest);
  // Observe delivery at the mock, not through the original wire. Drop that
  // wire without consuming its acceptance or settlement acknowledgment.
  await lostArrived.promise;
  const closed = once(lost.socket, "close");
  lost.socket.destroy();
  await closed;
  dropReply.resolve();
  let receipt;
  for (let i = 0; i < 100; i++) {
    const status = await connect(a.path);
    status.send({ op: "status", version: 4, requestId: lostRequest.requestId, token: lostRequest.token });
    receipt = await status.read();
    status.socket.destroy();
    if (receipt.kind === "settled") break;
    await delay(50);
  }
  assert.equal(receipt.kind, "settled");
  assert.equal(receipt.requestId, lostRequest.requestId);
  assert.equal(receipt.token, lostRequest.token);
  assert.equal(receipt.acceptedIdentity.sessionId, a.hello.identity.sessionId);
  assert(receipt.image.userEntryId.length > 0);
  const duplicate = await prepared(a.path, await identity(a.path));
  duplicate.send({ ...lostRequest, confirmation: duplicate.confirmation });
  assert.equal((await duplicate.read()).kind, "error");
  duplicate.socket.destroy();
  assert.equal(requests.length, 3);

  const textHello = await identity(a.path);
  const text = await connect(a.path);
  text.send({ op: "prompt-v4", version: 4, requestId: randomUUID(), token: randomUUID(),
    text: "Existing text compatibility", expected: textHello.identity, priorToken: null,
    attachPermit: textHello.attachPermit });
  assert.equal((await text.read()).kind, "accepted");
  let event;
  do { event = await text.read(); } while (event.kind === "delta");
  assert.equal(event.kind, "settled");
  text.socket.destroy();
  assert.equal(requests.length, 4);
  const latestText = requests[3].messages.findLast((message) => message.role === "user");
  assert(latestText);
  assert.match(JSON.stringify(latestText.content), /Existing text compatibility/);
  assert.doesNotMatch(JSON.stringify(latestText.content), /image_url/);

  const failing = await start("retryable-failure");
  const failedWire = await prepared(failing.path, failing.hello);
  const failedRequest = prompt({ confirmation: failedWire.confirmation, caption: failureCaption });
  failedWire.send(failedRequest);
  assert.equal((await failedWire.read()).kind, "accepted");
  await failureArrived.promise;
  assert.equal((await identity(failing.path)).attachPermit, undefined);
  failReply.resolve();
  const events = [];
  for (;;) {
    const { value, done } = await failedWire.next();
    if (done) break;
    events.push(JSON.parse(value));
  }
  failedWire.socket.destroy();
  assert(!events.some((event) => event.kind === "settled" || event.kind === "error"));
  async function checkUnconfirmed() {
    const status = await connect(failing.path);
    status.send({ op: "status", version: 4, requestId: failedRequest.requestId, token: failedRequest.token });
    assert.deepEqual(await status.read(), { kind: "error", error: "no matching settled run" });
    status.socket.destroy();
  }
  await checkUnconfirmed();
  const fresh = await identity(failing.path);
  assert.equal(fresh.identity.sessionId, failing.hello.identity.sessionId);
  assert.equal(typeof fresh.attachPermit, "string");
  assert.notEqual(fresh.attachPermit, failing.hello.attachPermit);
  assert.equal(fresh.capabilities["image-prompt-v1"], undefined);
  const retry = await connect(failing.path);
  retry.send({ op: "image-prepare-v1", version: 4, terminal: fresh.terminal,
    expected: fresh.identity, attachPermit: fresh.attachPermit });
  assert.equal((await retry.read()).kind, "error");
  retry.socket.destroy();
  const replay = await connect(failing.path);
  replay.send(failedRequest);
  assert.equal((await replay.read()).kind, "error");
  replay.socket.destroy();
  const freshText = { op: "prompt-v4", version: 4, requestId: randomUUID(), token: randomUUID(),
    text: "Fresh text after image failure", expected: fresh.identity, priorToken: null, attachPermit: fresh.attachPermit };
  const priorBinding = [{ requestId: failedRequest.requestId }, { token: failedRequest.token }];
  for (const fields of [...priorBinding, { attachPermit: failing.hello.attachPermit }]) {
    const refused = await connect(failing.path);
    refused.send({ ...freshText, ...fields });
    assert.equal((await refused.read()).kind, "error");
    refused.socket.destroy();
  }
  const freshWire = await connect(failing.path);
  freshWire.send(freshText);
  assert.equal((await freshWire.read()).kind, "accepted");
  do { event = await freshWire.read(); } while (event.kind === "delta");
  assert.equal(event.kind, "settled");
  assert.equal(event.requestId, freshText.requestId);
  assert.equal(event.token, freshText.token);
  freshWire.socket.destroy();
  await checkUnconfirmed();

  for (const fields of priorBinding) {
    const refused = await prepared(failing.path, await identity(failing.path));
    refused.send(prompt({ confirmation: refused.confirmation, ...fields }));
    assert.deepEqual(await refused.read(), { kind: "error", error: "busy, stale or duplicate" });
    refused.socket.destroy();
  }
  assert.equal(unavailableResponses, 1);
  assert.equal(requests.length, 6);
  const followUp = latestUser(requests[5]);
  assert.match(JSON.stringify(followUp?.content), /Fresh text after image failure/);
  assert.doesNotMatch(JSON.stringify(followUp?.content), /image_url/);

  // This hook runs after socket validation but before the installed bridge's
  // input hook. Change the model there instead of racing the socket handler.
  const switchModel = join(root, "switch-model.ts");
  writeFileSync(switchModel, `
    import installed from ${JSON.stringify(bridge)};
    export default function (pi) {
      pi.on("input", async (event, ctx) => {
        if (event.source !== "extension" || !event.images?.length) return;
        const model = ctx.modelRegistry.find("loopback", "text-only");
        if (!model || !await pi.setModel(model)) throw new Error("test model switch failed");
      });
      installed(pi);
    }
  `);
  const switching = await start("switch-after-confirmation", { bridge: switchModel });
  const selection = await prepared(switching.path, switching.hello);
  const refusedImage = prompt({ confirmation: selection.confirmation });
  selection.send(refusedImage);
  assert.deepEqual(await selection.read(), { kind: "error", error: "stale image selection" });
  assert.equal((await selection.next()).done, true);
  selection.socket.destroy();
  assert.equal(requests.length, 6);

  const afterSwitch = await identity(switching.path);
  assert.equal(afterSwitch.identity.sessionId, switching.hello.identity.sessionId);
  assert.equal(afterSwitch.capabilities["image-prompt-v1"], undefined);
  assert.equal(typeof afterSwitch.attachPermit, "string");
  assert.notEqual(afterSwitch.attachPermit, switching.hello.attachPermit);
  const afterSwitchText = { ...freshText, requestId: randomUUID(), token: randomUUID(),
    text: "Text after stale image refusal", expected: afterSwitch.identity, attachPermit: afterSwitch.attachPermit };
  for (const fields of [{ requestId: refusedImage.requestId }, { token: refusedImage.token }]) {
    const refused = await connect(switching.path);
    refused.send({ ...afterSwitchText, ...fields });
    assert.deepEqual(await refused.read(), { kind: "error", error: "busy, stale or duplicate" });
    refused.socket.destroy();
  }
  const afterSwitchWire = await connect(switching.path);
  afterSwitchWire.send(afterSwitchText);
  assert.equal((await afterSwitchWire.read()).kind, "accepted");
  do { event = await afterSwitchWire.read(); } while (event.kind === "delta");
  assert.equal(event.kind, "settled");
  assert.equal(event.token, afterSwitchText.token);
  afterSwitchWire.socket.destroy();
  assert.equal(requests.length, 7);
  assert.match(JSON.stringify(latestUser(requests[6])?.content), /Text after stale image refusal/);
  assert.doesNotMatch(JSON.stringify(requests[6].messages), /image_url/);
});
