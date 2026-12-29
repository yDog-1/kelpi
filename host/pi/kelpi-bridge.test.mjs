// Linux: node --test host/pi/kelpi-bridge.test.mjs (requires Pi 1.10.0 and Python 3 on PATH).
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { randomUUID } from "node:crypto";
import { once } from "node:events";
import { existsSync, lstatSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { createServer as createHttpServer } from "node:http";
import { createConnection, createServer } from "node:net";
import { userInfo } from "node:os";
import { createInterface } from "node:readline";
import { test } from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import bridge from "./kelpi-bridge.ts";

const uid = process.geteuid();
const dir = `${userInfo().homedir}/.kelpi-pi`;
const socketPath = (pid) => `${dir}/${pid}.sock`;
const hello = { op: "identity", version: 4 };
const extension = fileURLToPath(new URL("./kelpi-bridge.ts", import.meta.url));
const dialogExtension = fileURLToPath(new URL("../../docs/evidence/170/replacement/fixture/activity-dialog.ts", import.meta.url));

async function exchange(path, request) {
  const socket = createConnection(path);
  socket.setEncoding("utf8");
  socket.setTimeout(5000, () => socket.destroy(new Error("Timed out reading bridge reply")));
  try {
    await once(socket, "connect");
    socket.write(JSON.stringify(request) + "\n");
    let reply = "";
    for await (const chunk of socket) reply += chunk;
    assert(reply.endsWith("\n"), `Incomplete reply: ${reply}`);
    return reply.trimEnd().split("\n").map((line) => JSON.parse(line));
  } finally {
    socket.destroy();
  }
}

function startTicks(pid) {
  const stat = readFileSync(`/proc/${pid}/stat`, "utf8");
  return stat.match(/^\d+ \([\s\S]*\) [A-Za-z] (?:-?\d+ ){18}(\d+) /)[1];
}

function prompt(identity, attachment) {
  return {
    op: "prompt-v4", version: 4, requestId: randomUUID(), token: randomUUID(), text: "Bridge test prompt",
    expected: identity, ...attachment,
  };
}

function fakePi(branch = []) {
  const hooks = new Map();
  const messages = [];
  const ctx = {
    isIdle: () => true,
    sessionManager: { getSessionId: () => "test-session", getLeafId: () => branch.at(-1)?.id ?? null, getBranch: () => branch },
  };
  bridge({ on: (name, fn) => hooks.set(name, fn), sendMessage: (message) => messages.push(message) });
  return { emit: (name, event) => hooks.get(name)(event, ctx), messages };
}

test("private endpoint rejects filesystem conflicts and retains a live listener", async () => {
  const path = socketPath(process.pid);
  assert(!existsSync(path), `Test endpoint already exists: ${path}`);
  const pi = fakePi();
  await pi.emit("session_start");
  await pi.emit("session_shutdown");
  assert(!existsSync(path));
  const privateDir = lstatSync(dir);
  assert.equal(privateDir.uid, uid);
  assert.equal(privateDir.mode & 0o7777, 0o700);

  writeFileSync(path, "not a socket", { flag: "wx", mode: 0o600 });
  try {
    await assert.rejects(() => pi.emit("session_start"), /Not an owned socket/);
    assert.equal(readFileSync(path, "utf8"), "not a socket");
  } finally {
    rmSync(path);
  }

  const existing = createServer((socket) => {
    socket.on("error", () => {});
    socket.once("data", () => socket.end(JSON.stringify({ original: true }) + "\n"));
  });
  existing.listen(path);
  await once(existing, "listening");
  try {
    await assert.rejects(() => pi.emit("session_start"), /already listening/);
    assert(existsSync(path));
    assert.deepEqual(await exchange(path, hello), [{ original: true }]);
  } finally {
    await new Promise((resolve) => existing.close(resolve));
  }
});

test("uses the same account record as the SSH verifier rather than HOME", async () => {
  const root = mkdtempSync(`${userInfo().homedir}/.kp-`);
  const path = `${root}/.kelpi-pi/${process.pid}.sock`;
  const { PATH, HOME, KELPI_TEST_ACCOUNT_HOME } = process.env;
  writeFileSync(`${root}/getent`,
    '#!/bin/sh\n[ "$1" = passwd ] || exit 1\nprintf "test:x:%s:0::%s:/bin/sh\\n" "$2" "$KELPI_TEST_ACCOUNT_HOME"\n',
    { mode: 0o700 });
  process.env.PATH = `${root}:${PATH}`;
  process.env.HOME = "/not-the-registered-home";
  process.env.KELPI_TEST_ACCOUNT_HOME = root;
  const pi = fakePi();
  try {
    await pi.emit("session_start");
    assert(lstatSync(path).isSocket());
  } finally {
    await pi.emit("session_shutdown");
    for (const [key, value] of Object.entries({ PATH, HOME, KELPI_TEST_ACCOUNT_HOME })) {
      if (value === undefined) delete process.env[key];
      else process.env[key] = value;
    }
    rmSync(root, { recursive: true, force: true });
  }
});

test("reclaims a crashed listener's socket, and returning to a leaf does not revive its permit", async () => {
  const path = socketPath(process.pid);
  assert(!existsSync(path), `Test endpoint already exists: ${path}`);
  const child = spawn(process.execPath, ["-e", `require("node:net").createServer().listen(process.argv[1], () => process.stdout.write("ready"))`, path]);
  try {
    await once(child.stdout, "data");
  } finally {
    child.kill("SIGKILL");
    await once(child, "exit");
  }
  assert(lstatSync(path).isSocket());

  const pi = fakePi();
  await pi.emit("session_start");
  try {
    const [first] = await exchange(path, hello);
    assert.equal(first.activity, "idle");
    assert.deepEqual(first.capabilities, {
      identity: "kelpi-streamlocal-v1", "prompt-v4": "prompt-v4", status: "settlement-v4",
      activity: "pi-activity-v1", "history-v1": "branch-page-v1",
    });
    pi.emit("ui_prompt_start");
    assert.equal((await exchange(path, hello))[0].activity, "needs_input");
    pi.emit("ui_prompt_end");
    assert.equal((await exchange(path, hello))[0].activity, "idle");
    pi.emit("agent_start");
    pi.emit("agent_settled", { aborted: true });
    assert.equal((await exchange(path, hello))[0].activity, "unknown");
    pi.emit("session_tree", { oldLeafId: null, newLeafId: "other-leaf" });
    pi.emit("session_tree", { oldLeafId: "other-leaf", newLeafId: null });
    const stale = prompt(first.identity, { priorToken: null, attachPermit: first.attachPermit });
    assert.deepEqual(await exchange(path, stale), [{ kind: "error", error: "stale attachment" }]);
    const [fresh] = await exchange(path, hello);
    assert.deepEqual(fresh.identity, first.identity);
    assert.notEqual(fresh.attachPermit, first.attachPermit);
    assert.deepEqual(pi.messages, []);
  } finally {
    await pi.emit("session_shutdown");
  }
  assert(!existsSync(path));
});

test("history pages stay on the selected branch across appends and do not admit prompts", async () => {
  const path = socketPath(process.pid);
  const branch = Array.from({ length: 37 }, (_, i) => ({
    type: "message", id: `entry-${i}`, message: { role: "user", content: `日本語 ${i}` },
  }));
  const pi = fakePi(branch);
  await pi.emit("session_start");
  try {
    const [first] = await exchange(path, hello);
    const request = { op: "history-v1", version: 4, expected: first.identity, terminal: first.terminal };
    const [latest] = await exchange(path, request);
    assert.deepEqual(latest.entries.map((entry) => entry.id), branch.slice(21).map((entry) => entry.id));
    assert.equal(latest.older, true);
    assert.equal(latest.entries[0].message.content, "日本語 21");
    const older = (anchor) => ({ ...request, direction: "older", cursor: { epoch: latest.epoch, anchor, tail: "entry-36" } });
    branch.push({ type: "message", id: "new", message: { role: "assistant", content: [
      { type: "thinking", thinking: "not forwarded" }, { type: "text", text: "回答" },
    ] } });
    const [middle] = await exchange(path, older("entry-21"));
    const [start] = await exchange(path, older("entry-5"));
    const [append] = await exchange(path, { ...request, direction: "newer", cursor: { epoch: latest.epoch, anchor: "entry-36" } });
    assert.deepEqual([...start.entries, ...middle.entries, ...latest.entries, ...append.entries].map((entry) => entry.id),
      branch.map((entry) => entry.id));
    assert.equal(start.older, false);
    assert.deepEqual(append.entries[0].message.content, [{ type: "omitted" }, { type: "text", text: "回答" }]);
    assert.deepEqual(await exchange(path, { ...request, expected: { ...first.identity, sessionId: "different" } }),
      [{ kind: "history-changed" }]);
    pi.emit("session_tree", { oldLeafId: "new", newLeafId: "entry-36" });
    assert.deepEqual(await exchange(path, older("entry-21")), [{ kind: "history-changed" }]);
    assert.deepEqual(pi.messages, []);
  } finally {
    await pi.emit("session_shutdown");
  }
});

async function discover(child, pid = child.pid) {
  for (let attempt = 0; attempt < 100; attempt++) {
    if (child.exitCode !== null) throw new Error(`Pi exited with status ${child.exitCode}`);
    try {
      const [reply] = await exchange(socketPath(pid), hello);
      return reply;
    } catch (error) {
      if (!["ENOENT", "ECONNREFUSED"].includes(error.code)) throw error;
      await delay(50);
    }
  }
  throw new Error(`Pi did not start the bridge at ${socketPath(pid)}`);
}

function matchingRecord(lines, matches) {
  return new Promise((resolve) => {
    const receive = (line) => {
      const message = JSON.parse(line);
      if (matches(message)) {
        lines.off("line", receive);
        resolve(message);
      }
    };
    lines.on("line", receive);
  });
}

async function rpc(child, lines, type, fields = {}) {
  const id = randomUUID();
  const response = matchingRecord(lines, (message) => message.type === "response" && message.id === id);
  child.stdin.write(JSON.stringify({ id, type, ...fields }) + "\n");
  assert.equal((await response).success, true);
}

const ttySupervisor = `
import fcntl, os, pty, signal, subprocess, sys, termios

os.setsid()
master, slave = pty.openpty()
fcntl.ioctl(slave, termios.TIOCSCTTY, 0)
signal.signal(signal.SIGTTOU, signal.SIG_IGN)
with subprocess.Popen(sys.argv[1:], stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, preexec_fn=os.setpgrp) as pi:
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
sys.exit(pi.returncode)
`;

test("real Pi processes in the same cwd bind separately and retain v4 write and status guards", { timeout: 20_000 }, async (t) => {
  const cwd = mkdtempSync("/tmp/kelpi-bridge-test-");
  t.after(() => rmSync(cwd, { recursive: true, force: true }));
  const seenPrompts = [];
  const secondReply = Promise.withResolvers();
  t.after(secondReply.resolve);
  const model = createHttpServer(async (request, response) => {
    let body = "";
    for await (const chunk of request) body += chunk;
    seenPrompts.push(JSON.parse(body).messages.filter((message) => message.role === "user"));
    if (seenPrompts.length === 2) await secondReply.promise;
    if (body.includes("Synthetic Inbox error")) {
      response.writeHead(400, { "Content-Type": "application/json" });
      response.end(JSON.stringify({ error: { message: "Synthetic Inbox error" } }));
      return;
    }
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    const content = body.includes("Unicode boundary") ? ["x".repeat(65_535) + "😀", "later"] : ["Synthetic reply"];
    const deltas = content.map((text) => [{ role: "assistant", content: text }, null]);
    for (const [delta, stop] of [...deltas, [{}, "stop"]]) {
      response.write(`data: ${JSON.stringify({
        id: "synthetic", object: "chat.completion.chunk", created: 1, model: "fixture",
        choices: [{ index: 0, delta, finish_reason: stop }],
      })}\n\n`);
    }
    response.end("data: [DONE]\n\n");
  });
  model.listen(0, "127.0.0.1");
  await once(model, "listening");
  t.after(() => model.close());
  writeFileSync(`${cwd}/models.json`, JSON.stringify({ providers: { loopback: {
    baseUrl: `http://127.0.0.1:${model.address().port}/v1`, api: "openai-completions",
    apiKey: "synthetic", models: [{ id: "fixture" }],
  } } }));

  function start(runtime, terminal, withTty = false) {
    const args = ["--offline", "--no-extensions", "--mode", "rpc", "--no-session",
      "--provider", "loopback", "--model", "fixture", "-e", extension, "-e", dialogExtension];
    const options = { cwd, env: { ...process.env, PI_CODING_AGENT_DIR: cwd, XDG_RUNTIME_DIR: runtime, HC_TERMINAL_ID: terminal } };
    const child = withTty ? spawn("python3", ["-c", ttySupervisor, "pi", ...args], options) : spawn("pi", args, options);
    const exit = once(child, "exit");
    child.stderr.on("data", (data) => t.diagnostic(data.toString()));
    const lines = createInterface({ input: child.stdout });
    t.after(async () => {
      if (child.exitCode !== null || child.signalCode !== null) return;
      child.stdin.end();
      const watchdog = setTimeout(() => child.kill("SIGKILL"), 4000);
      try {
        await exit;
      } finally {
        clearTimeout(watchdog);
      }
    });
    return { child, exit, lines };
  }

  const a = start(`${cwd}/runtime-a`, "t42");
  const b = start("", "");
  const [first, second] = await Promise.all([discover(a.child), discover(b.child)]);
  assert.equal(first.terminal, "t42");
  assert(!("terminal" in second));
  for (const [proc, reply] of [[a.child, first], [b.child, second]]) {
    assert.equal(reply.kind, "identity");
    assert.equal(reply.bridge, "kelpi-streamlocal-v1");
    assert.equal(reply.version, 4);
    assert.equal(reply.activity, "idle");
    assert.equal(reply.identity.pid, proc.pid);
    assert.equal(reply.identity.startTicks, startTicks(proc.pid));
    assert(reply.identity.sessionId);
    assert(reply.identity.leafId === null || typeof reply.identity.leafId === "string");
    const socket = lstatSync(socketPath(proc.pid));
    assert(socket.isSocket());
    assert.equal(socket.uid, uid);
    assert.equal(socket.mode & 0o7777, 0o600);
  }
  assert.notEqual(first.identity.sessionId, second.identity.sessionId);
  assert(!existsSync(`${cwd}/bridge.sock`));

  const dialog = matchingRecord(b.lines, (message) => message.type === "extension_ui_request" && message.method === "confirm");
  const command = rpc(b.child, b.lines, "prompt", { message: "/inbox-confirm" });
  const { id: dialogId } = await dialog;
  assert.equal((await exchange(socketPath(b.child.pid), hello))[0].activity, "needs_input");
  assert.equal((await exchange(socketPath(a.child.pid), hello))[0].activity, "idle");
  b.child.stdin.write(JSON.stringify({ id: dialogId, type: "extension_ui_response", cancelled: true }) + "\n");
  await command;
  assert.deepEqual(await exchange(socketPath(b.child.pid), hello), [second]);

  const path = socketPath(a.child.pid);
  const history = { op: "history-v1", version: 4, expected: first.identity, terminal: first.terminal };
  for (const version of [undefined, 3, 5]) {
    assert.deepEqual(await exchange(path, { ...hello, version }), [{ kind: "error", error: "invalid input" }]);
  }
  assert.deepEqual(await exchange(path, prompt(first.identity, { priorToken: null })),
    [{ kind: "error", error: "stale attachment" }]);
  const send = prompt(first.identity, { priorToken: null, attachPermit: first.attachPermit });
  send.text += " 接続前の質問";
  assert.deepEqual(await exchange(path, { ...send, requireForeground: true }),
    [{ kind: "error", error: "not foreground" }]);
  for (const requireForeground of [null, 1, "true"]) {
    assert.deepEqual(await exchange(path, { ...send, requireForeground }),
      [{ kind: "error", error: "invalid input" }]);
  }
  assert.equal(seenPrompts.length, 0);
  for (const identity of [second.identity, ...Object.entries({
    startTicks: `${first.identity.startTicks}0`, sessionId: second.identity.sessionId, leafId: "old-leaf",
  }).map(([key, value]) => ({ ...first.identity, [key]: value }))]) {
    assert.deepEqual(await exchange(path, { ...send, expected: identity }), [{ kind: "error", error: "stale identity" }]);
  }
  const stream = await exchange(path, send);
  assert.deepEqual(stream[0], { kind: "accepted", version: 4, requestId: send.requestId, token: send.token });
  assert.equal(stream.slice(1, -1).map((event) => event.text).join(""), "Synthetic reply");
  const receipt = stream.at(-1);
  assert.equal(receipt.kind, "settled");
  assert.deepEqual(receipt.acceptedIdentity, first.identity);
  assert(receipt.settledIdentity.leafId);
  const status = { op: "status", version: 4, requestId: send.requestId, token: send.token };
  assert.deepEqual(await exchange(path, status), [receipt]);
  assert.equal((await exchange(path, hello))[0].activity, "done");
  assert.deepEqual(await exchange(path, { ...send, expected: receipt.settledIdentity, priorToken: send.token, attachPermit: undefined }),
    [{ kind: "error", error: "busy, stale or duplicate" }]);
  assert.equal(seenPrompts.length, 1);
  assert.match(JSON.stringify(seenPrompts[0]), /Bridge test prompt/);
  const [prior] = await exchange(path, history);
  assert.deepEqual(await exchange(socketPath(b.child.pid), history), [{ kind: "history-changed" }]);
  assert.equal(prior.kind, "history");
  assert.equal(prior.older, false);
  assert.match(JSON.stringify(prior.entries), /接続前の質問/);
  assert.match(JSON.stringify(prior.entries), /Synthetic reply/);
  assert.equal(seenPrompts.length, 1);

  const continuation = prompt(receipt.settledIdentity, { priorToken: send.token });
  const subscriber = createConnection(path);
  const records = createInterface({ input: subscriber });
  try {
    await once(subscriber, "connect");
    const firstLine = once(records, "line");
    subscriber.write(JSON.stringify(continuation) + "\n");
    const [accepted] = await firstLine;
    assert.equal(JSON.parse(accepted).kind, "accepted");
    const [busy] = await exchange(path, hello);
    assert.equal(busy.kind, "identity");
    assert.deepEqual(busy.capabilities, first.capabilities);
    assert.equal(busy.activity, "working");
    assert(!("attachPermit" in busy));
    const [activeHistory] = await exchange(path, history);
    assert.equal(activeHistory.kind, "history");
    assert.deepEqual(activeHistory.identity, busy.identity);
    assert.equal(activeHistory.entries.filter((entry) => entry.message?.role === "assistant").length, 1);
  } finally {
    subscriber.destroy();
    secondReply.resolve();
  }
  const recover = { ...status, requestId: continuation.requestId, token: continuation.token };
  let recovered;
  for (let attempt = 0; attempt < 100; attempt++) {
    [recovered] = await exchange(path, recover);
    if (recovered.kind === "settled") break;
    await delay(25);
  }
  assert.equal(recovered.kind, "settled");
  assert.deepEqual(recovered.acceptedIdentity, receipt.settledIdentity);
  assert.equal(recovered.text, "Synthetic reply");
  assert.equal(seenPrompts.length, 2);
  const [updated] = await exchange(path, { ...history, direction: "newer",
    cursor: { epoch: prior.epoch, anchor: prior.entries.at(-1).id } });
  assert.equal(updated.kind, "history");
  assert.equal(updated.entries.filter((entry) => entry.type === "custom_message").length, 1);
  assert.equal(updated.entries.filter((entry) => entry.message?.role === "assistant").length, 1);

  await rpc(a.child, a.lines, "new_session");
  const changed = await discover(a.child);
  assert.equal(changed.identity.pid, first.identity.pid);
  assert.equal(changed.identity.startTicks, first.identity.startTicks);
  assert.notEqual(changed.identity.sessionId, first.identity.sessionId);
  assert.equal(changed.activity, "idle");
  assert.deepEqual(await exchange(path, history), [{ kind: "history-changed" }]);
  assert.deepEqual(await exchange(path, recover), [{ kind: "error", error: "no matching settled run" }]);
  assert.deepEqual(await exchange(path, send), [{ kind: "error", error: "stale identity" }]);
  assert.deepEqual(await exchange(socketPath(b.child.pid), hello), [second]);

  const tty = start("", "t43", true);
  const [pidLine] = await once(tty.lines, "line");
  const ttyPid = Number(pidLine);
  assert(Number.isInteger(ttyPid) && ttyPid > 0);
  const ttyPath = socketPath(ttyPid);
  const attached = await discover(tty.child, ttyPid);
  const guarded = prompt(attached.identity, { priorToken: null, attachPermit: attached.attachPermit, requireForeground: true });
  guarded.text = "Unicode boundary";
  async function setForeground(command, pgrp) {
    const confirmed = once(tty.lines, "line");
    tty.child.stdin.write(command + "\n");
    assert.deepEqual(await confirmed, [String(pgrp)]);
  }
  await setForeground("background", tty.child.pid);
  assert.deepEqual(await exchange(ttyPath, guarded), [{ kind: "error", error: "not foreground" }]);
  assert.equal(seenPrompts.length, 2);
  await setForeground("foreground", ttyPid);
  const foregroundStream = await exchange(ttyPath, guarded);
  assert.equal(foregroundStream[0].kind, "accepted");
  assert.equal(foregroundStream.at(-1).kind, "settled");
  const deltaText = foregroundStream.slice(1, -1).map((event) => event.text).join("");
  const settledText = foregroundStream.at(-1).text;
  for (const text of [deltaText, settledText]) {
    assert.equal(text.length, 65_535, `Unexpected suffix ${JSON.stringify(text.slice(-5))}`);
    assert.match(text, /^x+$/);
  }
  assert.equal(seenPrompts.length, 3);
  tty.child.stdin.end();
  assert.deepEqual(await tty.exit, [0, null]);
  assert(!existsSync(ttyPath));

  const failed = matchingRecord(b.lines, (message) => message.type === "agent_settled");
  await rpc(b.child, b.lines, "prompt", { message: "Synthetic Inbox error" });
  await failed;
  assert.equal((await exchange(socketPath(b.child.pid), hello))[0].activity, "unknown");

  for (const { child, exit } of [a, b]) {
    child.stdin.end();
    assert.deepEqual(await exit, [0, null]);
    assert(!existsSync(socketPath(child.pid)));
  }
});
