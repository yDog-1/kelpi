import assert from "node:assert/strict";
import { spawn, spawnSync } from "node:child_process";
import { once } from "node:events";
import { writeFileSync } from "node:fs";
import { createInterface } from "node:readline";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";

const pi = "pi";
const extension = fileURLToPath(new URL("../../docs/evidence/244/fixture.ts", import.meta.url));
const supervisor = fileURLToPath(new URL("./tty-supervisor.py", import.meta.url));

export async function launchImageFixture({ root, model, children, identity }) {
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
    const child = spawn("python3", [supervisor, "stderr", pi, "--offline", "--no-extensions",
      "--mode", "rpc", "--no-session", "--no-tools",
      "--provider", "loopback", "--model", model, "-e", bridge], {
      cwd: root, env: { PATH: `${root}:${process.env.PATH}`, HOME: root, TMPDIR: "/tmp", TERM: "xterm-256color",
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

  return start;
}
