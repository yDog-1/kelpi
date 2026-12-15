import { chmodSync, readFileSync } from "node:fs";
import { createServer, type Server, type Socket } from "node:net";
import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";

type Identity = { pid: number; startTicks: string; sessionId: string; leafId: string | null };
type Run =
  | { requestId: string; phase: "pending"; prompt: string }
  | { requestId: string; phase: "accepted" | "settled"; text: string };

const limit = 64 * 1024;
const socketPath = `${process.cwd()}/bridge.sock`;

function identity(ctx: ExtensionContext): Identity {
  const stat = readFileSync("/proc/self/stat", "utf8");
  const fields = stat.slice(stat.lastIndexOf(")") + 2).split(" ");
  return {
    pid: process.pid,
    startTicks: fields[19],
    sessionId: ctx.sessionManager.getSessionId(),
    leafId: ctx.sessionManager.getLeafId(),
  };
}

function record(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function matches(value: unknown, current: Identity): boolean {
  return record(value) && value.pid === current.pid && value.startTicks === current.startTicks &&
    value.sessionId === current.sessionId && value.leafId === current.leafId;
}

export default function (pi: ExtensionAPI) {
  let server: Server | undefined;
  let run: Run | undefined;
  let subscriber: Socket | undefined;
  const sockets = new Set<Socket>();

  function send(socket: Socket, value: object, end = false) {
    const line = JSON.stringify(value) + "\n";
    if (socket.destroyed) return;
    if (socket.writableLength + Buffer.byteLength(line) > limit * 4) {
      socket.destroy();
    } else if (end) {
      socket.end(line);
    } else {
      socket.write(line);
    }
  }

  pi.on("session_start", async (_event, ctx) => {
    const bridge = createServer((socket) => {
      if (sockets.size >= 16) return socket.destroy();
      sockets.add(socket);
      socket.on("error", () => {});
      socket.on("close", () => {
        sockets.delete(socket);
        if (subscriber === socket) subscriber = undefined;
      });
      socket.setTimeout(30_000, () => socket.destroy());
      let input = Buffer.alloc(0);
      let handled = false;
      socket.on("data", (chunk: Buffer) => {
        if (handled) return;
        input = Buffer.concat([input, chunk]);
        if (input.length > limit) {
          handled = true;
          return send(socket, { kind: "error", error: "input too large" }, true);
        }
        const newline = input.indexOf(10);
        if (newline < 0) return;
        handled = true;
        let request: unknown;
        try {
          if (newline !== input.length - 1) throw new Error();
          request = JSON.parse(input.subarray(0, newline).toString("utf8"));
        } catch {
          return send(socket, { kind: "error", error: "invalid input" }, true);
        }
        if (!record(request)) return send(socket, { kind: "error", error: "invalid input" }, true);
        if (request.op === "identity") return send(socket, { kind: "identity", identity: identity(ctx) }, true);
        if (request.op === "status") {
          if (typeof request.requestId !== "string" || !run || request.requestId !== run.requestId) {
            return send(socket, { kind: "error", error: "unknown request" }, true);
          }
          return send(socket, { kind: "status", requestId: run.requestId, phase: run.phase, text: run.phase === "pending" ? "" : run.text }, true);
        }
        if (request.op !== "prompt" || typeof request.requestId !== "string" ||
            request.requestId.length === 0 || request.requestId.length > 256 ||
            typeof request.text !== "string" || request.text.length === 0) {
          return send(socket, { kind: "error", error: "invalid input" }, true);
        }
        if (!matches(request.expected, identity(ctx))) return send(socket, { kind: "error", error: "stale identity" }, true);
        if (run || !ctx.isIdle()) return send(socket, { kind: "error", error: "busy or duplicate" }, true);
        run = { requestId: request.requestId, phase: "pending", prompt: request.text };
        subscriber = socket;
        try {
          pi.sendUserMessage(request.text);
        } catch {
          send(socket, { kind: "error", error: "submission failed" }, true);
          subscriber = undefined;
        }
      });
    });
    await new Promise<void>((resolve, reject) => {
      bridge.once("error", reject);
      const mask = process.umask(0o177);
      try {
        bridge.listen(socketPath, () => {
          chmodSync(socketPath, 0o600);
          resolve();
        });
      } finally {
        process.umask(mask);
      }
    });
    server = bridge;
  });

  pi.on("before_agent_start", async (event) => {
    if (!run || run.phase !== "pending" || event.messageType !== "user" || event.prompt !== run.prompt) return;
    run = { requestId: run.requestId, phase: "accepted", text: "" };
    if (subscriber) send(subscriber, { kind: "accepted", requestId: run.requestId });
  });

  pi.on("message_update", async (event) => {
    if (!run || run.phase !== "accepted") return;
    const update = event.assistantMessageEvent;
    if (update.type !== "text_delta") return;
    const remaining = limit - run.text.length;
    const text = update.delta.slice(0, remaining);
    run.text += text;
    if (text && subscriber) send(subscriber, { kind: "delta", requestId: run.requestId, text });
  });

  pi.on("agent_settled", async () => {
    if (!run || run.phase !== "accepted") return;
    run = { ...run, phase: "settled" };
    if (subscriber) send(subscriber, { kind: "settled", requestId: run.requestId, text: run.text }, true);
    subscriber = undefined;
  });

  pi.on("session_shutdown", async () => {
    for (const socket of sockets) socket.destroy();
    const bridge = server;
    server = undefined;
    if (bridge) await new Promise<void>((resolve) => bridge.close(() => resolve()));
  });
}
