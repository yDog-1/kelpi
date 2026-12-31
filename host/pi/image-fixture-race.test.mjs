import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { createConnection } from "node:net";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { test } from "node:test";

const runnerPath = new URL("./image-fixture-runner.mjs", import.meta.url).pathname;

function descendants(parent) {
  const processes = new Map();
  for (const name of readdirSync("/proc")) {
    if (!/^\d+$/.test(name)) continue;
    try {
      const stat = readFileSync(`/proc/${name}/stat`, "utf8");
      const [state, ppid] = stat.slice(stat.lastIndexOf(")") + 2).split(" ");
      if (state !== "Z") processes.set(Number(name), Number(ppid));
    } catch (error) { if (error.code !== "ENOENT" && error.code !== "ESRCH") throw error; }
  }
  const found = new Set([parent]);
  let size;
  do {
    size = found.size;
    for (const [pid, ppid] of processes) if (found.has(ppid)) found.add(pid);
  } while (size !== found.size);
  found.delete(parent);
  return [...found];
}

async function waitFor(check, child) {
  for (let i = 0; i < 300; i++) {
    if (check()) return;
    if (child.exitCode !== null || child.signalCode !== null) throw new Error("runner exited before reaching the gate");
    await delay(50);
  }
  throw new Error("runner did not reach the gate");
}

function setup(t, mode) {
  const root = mkdtempSync(join(process.env.HOME, ".ki-race-"));
  const preload = join(root, "preload.cjs");
  const log = join(root, "ports");
  const gate = join(root, "gate");
  writeFileSync(preload, `
const net = require('node:net');
const fs = require('node:fs');
const emit = net.Server.prototype.emit;
let count = 0;
net.Server.prototype.emit = function (event, ...args) {
  if (event === 'listening') {
    count++;
    fs.appendFileSync(${JSON.stringify(log)}, this.address().port + '\\n');
    if (${JSON.stringify(mode)} !== 'timeout' && count === 5) {
      fs.writeFileSync(${JSON.stringify(gate)}, 'pending');
      setTimeout(() => emit.call(this, event, ...args), 300);
      return true;
    }
  }
  return emit.call(this, event, ...args);
};
if (${JSON.stringify(mode)} === 'cleanup-failure') {
  const close = net.Server.prototype.close;
  let injected = false;
  net.Server.prototype.close = function (callback) {
    if (!injected) {
      injected = true;
      return close.call(this, error => callback(error || new Error('synthetic close failure')));
    }
    return close.call(this, callback);
  };
}
if (${JSON.stringify(mode)} === 'timeout') {
  const timeout = AbortSignal.timeout;
  let calls = 0;
  AbortSignal.timeout = function (ms) { return timeout.call(this, ++calls === 4 ? 1500 : ms); };
}
`);
  let path = process.env.PATH;
  if (mode === "timeout") {
    const bin = join(root, "bin");
    mkdirSync(bin);
    const python = path.split(":").map(dir => join(dir, "python3")).find(existsSync);
    assert(python, "python3 must be on PATH");
    const wrapper = join(bin, "python3");
    writeFileSync(wrapper, `#!/bin/sh\nif [ -e '${root}/first' ]; then\n  echo $$ > '${gate}'\n  while IFS= read -r line; do :; done\n  exit 0\nfi\ntouch '${root}/first'\nexec '${python}' "$@"\n`);
    chmodSync(wrapper, 0o700);
    path = `${bin}:${path}`;
  }
  const child = spawn(process.execPath, [runnerPath], {
    env: { ...process.env, HOME: root, PATH: path, NODE_OPTIONS: `--require=${preload}` },
  });
  let output = "", errors = "";
  child.stdout.on("data", chunk => { output += chunk; });
  child.stderr.on("data", chunk => { errors += chunk; });
  const exited = once(child, "close");
  t.after(async () => {
    if (child.exitCode === null && child.signalCode === null) {
      const pids = descendants(child.pid);
      child.kill("SIGKILL");
      for (const pid of pids) { try { process.kill(pid, "SIGKILL"); } catch (error) { if (error.code !== "ESRCH") throw error; } }
    }
    await exited.catch(() => {});
    rmSync(root, { recursive: true, force: true });
  });
  return { root, log, gate, child, exited, output: () => output, errors: () => errors };
}

async function assertClean(run, pids) {
  for (const pid of pids) {
    try {
      const stat = readFileSync(`/proc/${pid}/stat`, "utf8");
      assert.equal(stat.slice(stat.lastIndexOf(")") + 2)[0], "Z", `process ${pid} is still live`);
    } catch (error) { if (error.code !== "ENOENT" && error.code !== "ESRCH") throw error; }
  }
  const ports = readFileSync(run.log, "utf8").trim().split("\n").map(Number);
  assert(ports.length > 0);
  for (const port of ports) {
    const socket = createConnection({ host: "127.0.0.1", port });
    const [error] = await once(socket, "error");
    assert.equal(error.code, "ECONNREFUSED", `listener on ${port} remains open`);
  }
  assert.deepEqual(readdirSync(run.root).filter(name => name.startsWith(".ki-")), []);
  assert.doesNotMatch(run.output(), /"event":"ready"/);
}

for (const [signal, code] of [["SIGINT", 130], ["SIGTERM", 143]]) {
  test(`${signal} before ready closes a pending listener and reaps Pi processes`, { timeout: 30000 }, async t => {
    const run = setup(t, "signal");
    await waitFor(() => existsSync(run.gate), run.child);
    const pids = descendants(run.child.pid);
    assert(pids.length >= 8, "all four supervisors and Pi processes started");
    run.child.kill(signal);
    await delay(50);
    if (run.child.exitCode === null && run.child.signalCode === null) run.child.kill(signal);
    assert.equal((await run.exited)[0], code, run.errors());
    await assertClean(run, pids);
  });
}

test("runner startup timeout reaps prior and pending processes and closes listeners", { timeout: 30000 }, async t => {
  const run = setup(t, "timeout");
  await waitFor(() => existsSync(run.gate), run.child);
  const pids = descendants(run.child.pid);
  assert(pids.length >= 3, "first Pi and both supervisors started");
  assert.equal((await run.exited)[0], 1, run.errors());
  assert.match(run.output(), /"event":"error"/);
  assert.match(run.errors(), /timeout|timed out/i);
  await assertClean(run, pids);
});

test("runner reports cleanup failure while still closing listeners and reaping processes", { timeout: 30000 }, async t => {
  const run = setup(t, "cleanup-failure");
  await waitFor(() => existsSync(run.gate), run.child);
  const pids = descendants(run.child.pid);
  assert(pids.length >= 8);
  run.child.kill("SIGTERM");
  assert.equal((await run.exited)[0], 1, run.errors());
  assert.match(run.errors(), /fixture cleanup failed/);
  assert.match(run.errors(), /synthetic close failure/);
  await assertClean(run, pids);
});
