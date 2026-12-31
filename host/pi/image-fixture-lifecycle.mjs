import { once } from "node:events";

const pendingListens = new WeakMap();

export async function listenLoopback(server, signal) {
  signal?.throwIfAborted();
  const listener = new AbortController();
  const listening = once(server, "listening", { signal: listener.signal });
  // Keep the actual listen operation observable even if its caller is cancelled.
  pendingListens.set(server, listening.then(() => {}, () => {}));
  try {
    server.listen(0, "127.0.0.1");
  } catch (error) {
    listener.abort();
    throw error;
  }
  const timeout = AbortSignal.timeout(10000);
  const combined = signal ? AbortSignal.any([signal, timeout]) : timeout;
  if (combined.aborted) throw combined.reason;
  let abort;
  try {
    await Promise.race([listening, new Promise((_, reject) => {
      abort = () => reject(combined.reason);
      combined.addEventListener("abort", abort, { once: true });
    })]);
    combined.throwIfAborted();
  } finally {
    combined.removeEventListener("abort", abort);
  }
}

export async function closeFixtureServer(server) {
  let deadline;
  try {
    await Promise.race([
      (async () => {
        if (!server.listening) await pendingListens.get(server);
        await new Promise((resolve, reject) => {
          server.close(error => {
            if (error && error.code !== "ERR_SERVER_NOT_RUNNING") reject(error);
            else resolve();
          });
          server.closeAllConnections?.();
        });
      })(),
      new Promise((_, reject) => {
        deadline = setTimeout(() => reject(new Error("fixture listener did not close")), 6000);
      }),
    ]);
  } finally {
    clearTimeout(deadline);
  }
}
