import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { createConnection } from "node:net";
import { readdirSync, readFileSync } from "node:fs";
import { createInterface } from "node:readline";
import { test } from "node:test";

function liveDescendants(parent) {
  const processes = new Map();
  for (const name of readdirSync("/proc")) {
    if (!/^\d+$/.test(name)) continue;
    try {
      const stat = readFileSync(`/proc/${name}/stat`, "utf8");
      const [state, ppid] = stat.slice(stat.lastIndexOf(")") + 2).split(" ");
      if (state !== "Z") processes.set(Number(name), Number(ppid));
    } catch (error) { if (error.code !== "ENOENT" && error.code !== "ESRCH") throw error; }
  }
  const descendants = new Set([parent]);
  let size;
  do {
    size = descendants.size;
    for (const [pid, ppid] of processes) if (descendants.has(ppid)) descendants.add(pid);
  } while (size !== descendants.size);
  descendants.delete(parent);
  return [...descendants];
}

for (const [signal, code] of [["SIGINT", 130], ["SIGTERM", 143]]) {
  test(`${signal} closes the runner listener`, { timeout: 20000 }, async t => {
    const child = spawn(process.execPath, [new URL("./image-fixture-runner.mjs", import.meta.url).pathname]);
    t.after(() => { if (child.exitCode === null && child.signalCode === null) child.kill("SIGKILL"); });
    const lines = createInterface({ input: child.stdout })[Symbol.asyncIterator]();
    let ready;
    while (!ready) {
      const line = await lines.next();
      assert(!line.done);
      const event = JSON.parse(line.value);
      if (event.event === "ready") ready = event;
    }
    const descendants = liveDescendants(child.pid);
    assert(descendants.length >= 8, "four supervisors and Pi processes started");
    const exited = once(child, "exit");
    child.kill(signal);
    assert.equal((await exited)[0], code);
    for (const pid of descendants) {
      try {
        const stat = readFileSync(`/proc/${pid}/stat`, "utf8");
        assert.equal(stat.slice(stat.lastIndexOf(")") + 2)[0], "Z", `process ${pid} is still live`);
      } catch (error) { if (error.code !== "ENOENT" && error.code !== "ESRCH") throw error; }
    }
    assert.deepEqual(Object.keys(ready.endpoints).sort(), ["image-a", "image-b", "lost-reply", "unsupported"]);
    for (const endpoint of Object.values(ready.endpoints)) {
      const socket = createConnection(endpoint);
      const [error] = await once(socket, "error");
      assert.equal(error.code, "ECONNREFUSED");
    }
  });
}
