// Linux: node --test host/pi/kelpi-image-bridge.test.mjs
import assert from "node:assert/strict";
import { spawn, spawnSync } from "node:child_process";
import { randomUUID } from "node:crypto";
import { once } from "node:events";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { createServer } from "node:http";
import { createConnection } from "node:net";
import { createInterface } from "node:readline";
import { userInfo } from "node:os";
import { test } from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";

const pi = "pi";
const extension = fileURLToPath(new URL("../../docs/evidence/244/fixture.ts", import.meta.url));
const probe = readFileSync(new URL("../../docs/evidence/176/probe.py", import.meta.url), "utf8");
const png = probe.match(/^PIXEL = "([^"]+)"/m)[1];
const supervisor = `
import fcntl, os, pty, signal, subprocess, sys, termios
os.setsid()
master, slave = pty.openpty()
fcntl.ioctl(slave, termios.TIOCSCTTY, 0)
signal.signal(signal.SIGTTOU, signal.SIG_IGN)
with subprocess.Popen(sys.argv[1:], stdin=subprocess.PIPE,
                      stdout=sys.stderr, preexec_fn=os.setpgrp) as pi:
    try:
        os.tcsetpgrp(slave, pi.pid)
        print(pi.pid, flush=True)
        for command in sys.stdin:
            os.tcsetpgrp(slave, pi.pid if command.strip() == 'foreground' else os.getpgrp())
            print(os.tcgetpgrp(slave), flush=True)
    finally:
        pi.stdin.close()
        try:
            pi.wait(timeout=3)
        except subprocess.TimeoutExpired:
            pi.kill()
`;

async function connect(path) {
  const socket = createConnection(path);
  socket.setTimeout(5000, () => socket.destroy(new Error("bridge reply timed out")));
  await once(socket, "connect");
  const lines = createInterface({ input: socket })[Symbol.asyncIterator]();
  return {
    socket,
    send: (value) => socket.write(JSON.stringify(value) + "\n"),
    next: () => lines.next(),
    async read() {
      const { value, done } = await lines.next();
      assert(!done, "bridge closed before its reply");
      return JSON.parse(value);
    },
  };
}

async function identity(path) {
  const wire = await connect(path);
  try {
    wire.send({ op: "identity", version: 4 });
    return await wire.read();
  } finally {
    wire.socket.destroy();
  }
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

test("image fixture sends only the selected foreground Pi's exact image and caption", { timeout: 30000 }, async (t) => {
  const root = mkdtempSync(`${userInfo().homedir}/.kelpi-image-test-`);
  const children = [];
  const dropReply = Promise.withResolvers();
  t.after(async () => {
    dropReply.resolve();
    try {
      await Promise.all(children.map((stop) => stop()));
    } finally {
      model.closeAllConnections();
      model.close();
      rmSync(root, { recursive: true, force: true });
    }
  });
  const requests = [];
  let unavailableResponses = 0;
  const model = createServer(async (req, res) => {
    let body = "";
    for await (const chunk of req) body += chunk;
    requests.push(JSON.parse(body));
    if (body.includes("Dropped receipt")) await dropReply.promise;
    if (body.includes("Retryable failure fixture")) {
      unavailableResponses++;
      res.writeHead(503, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ error: { message: "synthetic unavailable" } }));
      return;
    }
    res.writeHead(200, { "Content-Type": "text/event-stream" });
    for (const [delta, finish_reason] of [[{ role: "assistant", content: "Synthetic reply" }, null], [{}, "stop"]]) {
      res.write(`data: ${JSON.stringify({ id: "fixture", object: "chat.completion.chunk", created: 1,
        model: "fixture", choices: [{ index: 0, delta, finish_reason }] })}\n\n`);
    }
    res.end("data: [DONE]\n\n");
  });
  writeFileSync(`${root}/getent`, `#!/bin/sh\n[ "$1" = passwd ] || exit 1\nprintf 'fixture:x:%s:0::%s:/bin/sh\\n' "$2" "$KELPI_TEST_ACCOUNT_HOME"\n`, { mode: 0o700 });
  model.listen(0, "127.0.0.1");
  await once(model, "listening");
  writeFileSync(`${root}/settings.json`, JSON.stringify({
    retry: { enabled: false, provider: { maxRetries: 0 } }, compaction: { enabled: false },
  }));
  writeFileSync(`${root}/models.json`, JSON.stringify({ providers: { loopback: {
    baseUrl: `http://127.0.0.1:${model.address().port}/v1`, api: "openai-completions", apiKey: "synthetic",
    models: [{ id: "fixture", input: ["text", "image"] }, { id: "text-only", input: ["text"] }],
  } } }));

  const version = spawnSync(pi, ["--version"], {
    timeout: 5000, encoding: "utf8", env: { PATH: process.env.PATH, HOME: root, PI_CODING_AGENT_DIR: root },
  });
  assert.equal(version.status, 0, version.error?.message ?? version.stderr);
  assert.match(version.stdout.trim(), /^(?:pi\s+)?1\.10\.0$/);

  async function start(terminal, { model = "fixture", bridge = extension } = {}) {
    const child = spawn("python3", ["-c", supervisor, pi, "--offline", "--no-extensions",
      "--mode", "rpc", "--no-session", "--no-tools",
      "--provider", "loopback", "--model", model, "-e", bridge], {
      cwd: root, env: { PATH: `${root}:${process.env.PATH}`, HOME: root, TMPDIR: root, TERM: "xterm-256color",
        KELPI_TEST_ACCOUNT_HOME: root, PI_CODING_AGENT_DIR: root, HC_TERMINAL_ID: terminal },
    });
    let stderr = "";
    child.stderr.on("data", (data) => { stderr = (stderr + data).slice(-4000); });
    const exited = once(child, "exit");
    children.push(async () => {
      if (child.exitCode !== null || child.signalCode !== null) return;
      child.stdin.end();
      const watchdog = setTimeout(() => child.kill("SIGKILL"), 4000);
      try { await exited; } finally { clearTimeout(watchdog); }
    });
    const lines = createInterface({ input: child.stdout })[Symbol.asyncIterator]();
    const first = await lines.next();
    assert(!first.done, "Pi supervisor did not start");
    const pid = Number(first.value);
    const path = `${root}/.kelpi-pi/${pid}.sock`;
    for (let i = 0; i < 100; i++) {
      if (child.exitCode !== null) throw new Error(`Pi exited: ${child.exitCode}`);
      try {
        return {
          path, hello: await identity(path),
          async foreground(value) {
            child.stdin.write(`${value ? "foreground" : "background"}\n`);
            const result = await lines.next();
            assert(!result.done);
            assert.equal(Number(result.value) === pid, value);
          },
        };
      } catch (error) {
        if (!["ENOENT", "ECONNREFUSED"].includes(error.code)) throw error;
        await delay(50);
      }
    }
    throw new Error(`Pi bridge did not start: ${path}\n${stderr}`);
  }

  const a = await start("image-a");
  const b = await start("image-b");
  assert.notEqual(a.hello.identity.sessionId, b.hello.identity.sessionId);
  assert.equal(a.hello.terminal, "image-a");
  assert.equal(b.hello.terminal, "image-b");
  for (const { hello } of [a, b]) {
    assert.equal(hello.capabilities["image-prompt-v1"], "image-prompt-v1");
  }

  const unsupported = await start("unsupported", { model: "text-only" });
  const ordinary = await start("ordinary", { bridge: fileURLToPath(new URL("./kelpi-bridge.ts", import.meta.url)) });
  for (const target of [unsupported, ordinary]) {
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
  for (const fields of [{ terminal: b.hello.terminal }, { expected: b.hello.identity }]) {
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

  // The fixture accepts only the agreed PNG, not arbitrary image payloads.
  const invalid = await prepared(a.path, await identity(a.path));
  invalid.send(prompt({ confirmation: invalid.confirmation, png: Buffer.from("not the fixture image").toString("base64") }));
  const rejection = await invalid.read();
  assert.notEqual(rejection.kind, "accepted");
  invalid.socket.destroy();
  await delay(150);
  assert.equal(requests.length, 0);

  async function commit(target, caption) {
    const wire = await prepared(target.path, await identity(target.path));
    const request = prompt({ confirmation: wire.confirmation, caption });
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
  const first = await commit(a, "Image for session A 日本語");
  oldSelection.send(prompt({ confirmation: oldSelection.confirmation }));
  assert.equal((await oldSelection.read()).kind, "error");
  oldSelection.socket.destroy();
  const oldLeaf = await connect(a.path);
  oldLeaf.send({ op: "image-prepare-v1", version: 4, terminal: oldHello.terminal,
    expected: oldHello.identity, attachPermit: oldHello.attachPermit });
  assert.equal((await oldLeaf.read()).kind, "error");
  oldLeaf.socket.destroy();
  const second = await commit(b, undefined);
  assert.equal(requests.length, 2);
  for (const [index, request] of [first, second].entries()) {
    const messages = requests[index].messages.filter((message) => message.role === "user");
    assert.equal(messages.length, 1);
    assert.deepEqual(messages[0].content, [
      ...(request.caption ? [{ type: "text", text: request.caption }] : []),
      { type: "image_url", image_url: { url: `data:image/png;base64,${png}` } },
    ]);
  }

  const lost = await prepared(a.path, await identity(a.path));
  const lostRequest = prompt({ confirmation: lost.confirmation, caption: "Dropped receipt" });
  lost.send(lostRequest);
  const accepted = await lost.read();
  assert.equal(accepted.kind, "accepted");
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
  assert.equal(receipt.image.userEntryId, accepted.userEntryId);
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
  const failedRequest = prompt({ confirmation: failedWire.confirmation, caption: "Retryable failure fixture" });
  failedWire.send(failedRequest);
  assert.equal((await failedWire.read()).kind, "accepted");
  const events = [];
  for (;;) {
    const { value, done } = await failedWire.next();
    if (done) break;
    events.push(JSON.parse(value));
  }
  failedWire.socket.destroy();
  assert(!events.some((event) => event.kind === "settled"));
  const status = await connect(failing.path);
  status.send({ op: "status", version: 4, requestId: failedRequest.requestId, token: failedRequest.token });
  assert.equal((await status.read()).kind, "error");
  status.socket.destroy();
  const fresh = await identity(failing.path);
  const retry = await connect(failing.path);
  retry.send({ op: "image-prepare-v1", version: 4, terminal: fresh.terminal,
    expected: fresh.identity, attachPermit: fresh.attachPermit });
  assert.equal((await retry.read()).kind, "error");
  retry.socket.destroy();
  const replay = await connect(failing.path);
  replay.send(failedRequest);
  assert.equal((await replay.read()).kind, "error");
  replay.socket.destroy();
  await delay(3000);
  const failures = requests.filter((request) => request.messages.some((message) => message.role === "user" &&
    JSON.stringify(message.content).includes("Retryable failure fixture")));
  assert.equal(failures.length, 1);
  assert.equal(unavailableResponses, 1);
  assert.equal(requests.length, 5);
});
