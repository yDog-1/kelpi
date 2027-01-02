import assert from "node:assert/strict";
import { spawn, spawnSync } from "node:child_process";
import { readFileSync, writeFileSync } from "node:fs";
import { createInterface } from "node:readline";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import { listenLoopback } from "./image-fixture-lifecycle.mjs";

function abortable(promise, signal) {
  if (signal.aborted) return Promise.reject(signal.reason);
  return new Promise((resolve, reject) => {
    const abort = () => reject(signal.reason);
    signal.addEventListener("abort", abort, { once: true });
    promise.then(resolve, reject).finally(() => signal.removeEventListener("abort", abort));
  });
}

const pi = "pi";
const extension = fileURLToPath(new URL("../../docs/evidence/244/fixture.ts", import.meta.url));
const supervisor = fileURLToPath(new URL("./tty-supervisor.py", import.meta.url));

export async function launchImageFixture({ root, model, children, identity, signal, startupTimeoutMs = 10000 }) {
  signal?.throwIfAborted();
  writeFileSync(`${root}/getent`, `#!/bin/sh\n[ "$1" = passwd ] || exit 1\nprintf 'fixture:x:%s:0::%s:/bin/sh\\n' "$2" "$KELPI_TEST_ACCOUNT_HOME"\n`, { mode: 0o700 });
  await listenLoopback(model, signal);
  signal?.throwIfAborted();
  writeFileSync(`${root}/settings.json`, JSON.stringify({
    retry: { enabled: false, provider: { maxRetries: 0 } }, compaction: { enabled: false },
  }));
  writeFileSync(`${root}/models.json`, JSON.stringify({ providers: { loopback: {
    baseUrl: `http://127.0.0.1:${model.address().port}/v1`, api: "openai-completions", apiKey: "synthetic",
    models: [{ id: "fixture", input: ["text", "image"] }, { id: "text-only", input: ["text"] },
      { id: "wrong-api", api: "openai-responses", input: ["text", "image"] }],
  } } }));

  const version = spawnSync(pi, ["--version"], {
    timeout: 5000, encoding: "utf8", env: { PATH: process.env.PATH, HOME: root, PI_CODING_AGENT_DIR: root },
  });
  assert.equal(version.status, 0, version.error?.message ?? version.stderr);
  assert.match(version.stdout.trim(), /^(?:pi\s+)?1\.10\.0$/);

  async function start(terminal, { model = "fixture", bridge = extension, imageOptIn } = {}) {
    const startupSignal = signal ? AbortSignal.any([signal, AbortSignal.timeout(startupTimeoutMs)]) : AbortSignal.timeout(startupTimeoutMs);
    startupSignal.throwIfAborted();
    const child = spawn("python3", [supervisor, "stderr", pi, "--offline", "--no-extensions",
      "--mode", "rpc", "--no-session", "--no-tools",
      "--provider", "loopback", "--model", model, "-e", bridge], {
      cwd: root, env: { PATH: `${root}:${process.env.PATH}`, HOME: root, TMPDIR: "/tmp", TERM: "xterm-256color",
        KELPI_TEST_ACCOUNT_HOME: root, PI_CODING_AGENT_DIR: root, HC_TERMINAL_ID: terminal,
        ...(imageOptIn === undefined ? {} : { KELPI_PI_IMAGE_INPUT: imageOptIn }) },
    });
    let stderr = "";
    let stdinError;
    child.stdin.on("error", error => { if (error.code !== "EPIPE") stdinError = error; });
    child.stderr.on("data", (data) => { stderr = (stderr + data).slice(-4000); });
    let pid;
    const closed = new Promise((resolve, reject) => {
      child.once("error", reject);
      child.once("close", resolve);
    });
    closed.catch(() => {});
    // Register cleanup before any asynchronous startup work.
    children.push(async () => {
      if (child.exitCode === null && child.signalCode === null) child.stdin.end();
      let forced = false;
      const watchdog = setTimeout(() => { forced = true; child.kill("SIGKILL"); }, 4000);
      let deadline;
      try {
        await Promise.race([closed, new Promise((_, reject) => {
          deadline = setTimeout(() => reject(new Error("supervisor did not close")), 6000);
        })]);
      } finally { clearTimeout(watchdog); clearTimeout(deadline); }
      if (stdinError) throw stdinError;
      if (forced && !pid) throw new Error("supervisor required SIGKILL before reporting its Pi PID");
      if (pid) {
        for (let i = 0; i < 100; i++) {
          try {
            const stat = readFileSync(`/proc/${pid}/stat`, "utf8");
            if (stat.slice(stat.lastIndexOf(")") + 2).startsWith("Z")) return;
          } catch (error) {
            if (error.code === "ENOENT") return;
            throw error;
          }
          await delay(50);
        }
        throw new Error(`Pi process ${pid} still alive after supervisor closed`);
      }
    });
    const lines = createInterface({ input: child.stdout })[Symbol.asyncIterator]();
    const first = await abortable(lines.next(), startupSignal);
    assert(!first.done, "Pi supervisor did not start");
    pid = Number(first.value);
    assert(Number.isSafeInteger(pid) && pid > 0, "invalid Pi supervisor pid");
    const path = `${root}/.kelpi-pi/${pid}.sock`;
    for (let i = 0; i < 100; i++) {
      startupSignal.throwIfAborted();
      if (child.exitCode !== null || child.signalCode !== null) throw new Error(`Pi exited: ${child.exitCode ?? child.signalCode}`);
      try {
        return {
          path, hello: await abortable(identity(path, { signal: startupSignal }), startupSignal),
          async foreground(value) {
            await new Promise((resolve, reject) => {
              child.stdin.write(`${value ? "foreground" : "background"}\n`, error => error ? reject(error) : resolve());
            });
            const result = await abortable(lines.next(), AbortSignal.timeout(5000));
            assert(!result.done);
            assert.equal(Number(result.value) === pid, value);
          },
        };
      } catch (error) {
        if (!["ENOENT", "ECONNREFUSED"].includes(error.code)) throw error;
        await delay(50, undefined, { signal: startupSignal });
      }
    }
    throw new Error(`Pi bridge did not start: ${path}\n${stderr}`);
  }

  return start;
}
