import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { createConnection } from "node:net";
import { createInterface } from "node:readline";
import { test } from "node:test";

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
    const exited = once(child, "exit");
    child.kill(signal);
    assert.equal((await exited)[0], code);
    assert.deepEqual(Object.keys(ready.endpoints).sort(), ["image-a", "image-b", "lost-reply", "unsupported"]);
    for (const endpoint of Object.values(ready.endpoints)) {
      const socket = createConnection(endpoint);
      const [error] = await once(socket, "error");
      assert.equal(error.code, "ECONNREFUSED");
    }
  });
}
