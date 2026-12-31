import assert from "node:assert/strict";
import { once } from "node:events";
import { createConnection } from "node:net";
import { createInterface } from "node:readline";

export async function connect(path, { signal } = {}) {
  const socket = createConnection({ ...(typeof path === "string" ? { path } : path), signal });
  // Abort and timeout can destroy an established socket while readline is pending.
  socket.on("error", () => {});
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

export async function identity(path, { signal } = {}) {
  const wire = await connect(path, { signal });
  try {
    wire.send({ op: "identity", version: 4 });
    return await wire.read();
  } finally {
    wire.socket.destroy();
  }
}
