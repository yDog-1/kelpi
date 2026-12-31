import assert from "node:assert/strict";
import { once } from "node:events";
import { spawn } from "node:child_process";
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { createServer } from "node:http";
import { createConnection } from "node:net";
import { join } from "node:path";
import { test } from "node:test";
import { launchImageFixture } from "./image-fixture-launch.mjs";

// Fake executables keep these tests independent of Pi, Python, and the PTY.
async function fixture(t, { announce = true, identity, signal, startupTimeoutMs = 100 } = {}) {
  const root = mkdtempSync(join(process.env.HOME, ".ki-cleanup-"));
  const bin = join(root, "bin");
  mkdirSync(bin);
  function executable(name, body) {
    const path = join(bin, name);
    writeFileSync(path, `#!/bin/sh\n${body}\n`);
    chmodSync(path, 0o700);
  }
  executable("pi", "echo 1.10.0");
  executable("python3", `echo $$ > '${root}/supervisor.pid'\n${announce ? "echo $$" : ":"}\nwhile IFS= read -r line; do :; done`);
  const oldPath = process.env.PATH;
  process.env.PATH = `${bin}:${oldPath}`;
  const children = [];
  const model = createServer();
  t.after(async () => {
    await Promise.allSettled(children.map(stop => stop()));
    model.closeAllConnections();
    if (model.listening) {
      const closed = once(model, "close");
      model.close();
      await closed;
    }
    process.env.PATH = oldPath;
    rmSync(root, { recursive: true, force: true });
  });
  const start = await launchImageFixture({ root, model, children, identity, signal, startupTimeoutMs });
  return { start, children, root, model };
}

async function bounded(promise) {
  let timer;
  try {
    return await Promise.race([
      promise,
      new Promise((_, reject) => { timer = setTimeout(() => reject(new Error("startup did not terminate")), 1500); }),
    ]);
  } finally {
    clearTimeout(timer);
  }
}

async function stopped(children, root, model) {
  assert(existsSync(join(root, "supervisor.pid")), "fake supervisor started");
  const pid = Number(readFileSync(join(root, "supervisor.pid"), "utf8"));
  await Promise.all(children.map(stop => stop()));
  assert.throws(() => process.kill(pid, 0), { code: "ESRCH" });
  const port = model.address().port;
  model.closeAllConnections();
  await new Promise((resolve, reject) => model.close(error => error ? reject(error) : resolve()));
  const socket = createConnection({ host: "127.0.0.1", port });
  const [error] = await once(socket, "error");
  assert.equal(error.code, "ECONNREFUSED");
}

test("runner startup failure reaps the previously started Pi", { timeout: 20000 }, async t => {
  const root = mkdtempSync(join(process.env.HOME, ".ki-failure-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const pi = process.env.PATH.split(":").map(path => join(path, "pi")).find(existsSync);
  assert(pi, "pinned Pi must be on PATH");
  const bin = join(root, "bin");
  mkdirSync(bin);
  const wrapper = join(bin, "pi");
  writeFileSync(wrapper, `#!/bin/sh\nif [ "$1" = --version ]; then\n  if [ -e '${root}/version' ]; then echo synthetic-failure >&2; exit 1; fi\n  touch '${root}/version'\nelse\n  echo $$ > '${root}/pi.pid'\nfi\nexec '${pi}' "$@"\n`, { mode: 0o700 });
  const runner = spawn(process.execPath, [new URL("./image-fixture-runner.mjs", import.meta.url).pathname], {
    env: { ...process.env, PATH: `${bin}:${process.env.PATH}`, HOME: root },
  });
  t.after(() => { if (runner.exitCode === null && runner.signalCode === null) runner.kill("SIGKILL"); });
  let output = "", errors = "";
  runner.stdout.on("data", chunk => { output += chunk; });
  runner.stderr.on("data", chunk => { errors += chunk; });
  const [code] = await once(runner, "exit");
  assert.equal(code, 1, errors);
  assert.match(output, /"event":"error"/);
  assert.match(errors, /synthetic-failure/);
  const pid = Number(readFileSync(join(root, "pi.pid"), "utf8"));
  assert.throws(() => process.kill(pid, 0), { code: "ESRCH" });
  assert.deepEqual(readdirSync(root).filter(name => name.startsWith(".ki-")), []);
});

test("closed supervisor stdin does not interrupt cleanup", { timeout: 5000 }, async t => {
  const { start, children, root, model } = await fixture(t, { identity: async () => ({}) });
  writeFileSync(join(root, "bin", "python3"), `#!/bin/sh\necho $$ > '${root}/supervisor.pid'\nexec 0<&-\necho $$\nsleep 0.2\n`, { mode: 0o700 });
  const target = await start("test");
  await new Promise(resolve => setTimeout(resolve, 30));
  const foreground = target.foreground(true);
  await assert.rejects(foreground);
  await stopped(children, root, model);
});

test("identity failure leaves a stoppable supervisor", { timeout: 5000 }, async t => {
  const failure = new Error("identity failed");
  const { start, children, root, model } = await fixture(t, { identity: async () => { throw failure; } });
  await assert.rejects(bounded(start("test")), error => error === failure);
  await stopped(children, root, model);
});

test("startup timeout interrupts a supervisor that never announces its PID", { timeout: 5000 }, async t => {
  const { start, children, root, model } = await fixture(t, { announce: false, identity: async () => assert.fail("unexpected identity") });
  await assert.rejects(bounded(start("test")), { name: "TimeoutError" });
  await stopped(children, root, model);
});

test("abort interrupts identity retries and allows supervisor cleanup", { timeout: 5000 }, async t => {
  const controller = new AbortController();
  let firstAttempt;
  const attempted = new Promise(resolve => { firstAttempt = resolve; });
  const { start, children, root, model } = await fixture(t, {
    signal: controller.signal,
    startupTimeoutMs: 10000,
    identity: async () => {
      firstAttempt();
      throw Object.assign(new Error("socket not ready"), { code: "ENOENT" });
    },
  });
  const starting = start("test");
  starting.catch(() => {});
  await bounded(attempted);
  controller.abort();
  await assert.rejects(bounded(starting), { name: "AbortError" });
  await stopped(children, root, model);
});
