import { randomUUID } from "node:crypto";
import { chmodSync, readFileSync } from "node:fs";
import { createServer, type Server, type Socket } from "node:net";
import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";

type Identity = { pid: number; startTicks: string; sessionId: string; leafId: string | null };
type Binding = { requestId: string; token: string };
type Run = Binding & (
  | { phase: "pending" | "starting"; prompt: string; expected: Identity }
  | { phase: "unconfirmed" }
  | { phase: "accepted"; prompt: string; text: string; acceptedIdentity: Identity; entryId: string }
  | { phase: "settled"; text: string; acceptedIdentity: Identity; settledIdentity: Identity }
);

const version = 4;
const promptType = "kelpi-s02-prompt";
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

const limit = 64 * 1024;
const maxRecord = 6 * limit + 4096;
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

function sameSession(value: Record<string, unknown>, current: Identity): boolean {
  return value.pid === current.pid && value.startTicks === current.startTicks && value.sessionId === current.sessionId;
}

function matches(value: unknown, current: Identity): boolean {
  return record(value) && sameSession(value, current) && value.leafId === current.leafId;
}

function binding({ requestId, token }: Binding) {
  return { version, requestId, token };
}

function receipt(run: Extract<Run, { phase: "settled" }>) {
  return {
    kind: "settled", ...binding(run), acceptedIdentity: run.acceptedIdentity,
    settledIdentity: run.settledIdentity, text: run.text,
  };
}

function owns(message: unknown, run: Binding & { prompt: string }): boolean {
  return record(message) && message.customType === promptType && message.content === run.prompt &&
    record(message.details) && message.details.token === run.token;
}

export default function (pi: ExtensionAPI) {
  let server: Server | undefined;
  let run: Run | undefined;
  let attach: { identity: Identity; permit: string } | undefined;
  let predecessor: string | undefined;
  let subscriber: Socket | undefined;
  const requestIds = new Set<string>();
  const tokens = new Set<string>();
  const sockets = new Set<Socket>();

  function send(socket: Socket, value: object, end = false) {
    const line = JSON.stringify(value) + "\n";
    if (socket.destroyed) return;
    if (socket.writableLength + Buffer.byteLength(line) > maxRecord) {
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
          const line = new TextDecoder("utf-8", { fatal: true }).decode(input.subarray(0, newline));
          request = JSON.parse(line);
          if (JSON.stringify(request) !== line) throw new Error("expected compact JSON without duplicate keys");
        } catch {
          return send(socket, { kind: "error", error: "invalid input" }, true);
        }
        if (!record(request)) return send(socket, { kind: "error", error: "invalid input" }, true);
        if (request.op === "identity") {
          const current = identity(ctx);
          if (!ctx.isIdle() || (run && run.phase !== "settled")) {
            return send(socket, { kind: "identity", identity: current }, true);
          }
          if (!attach || !matches(attach.identity, current)) attach = { identity: current, permit: randomUUID() };
          return send(socket, { kind: "identity", identity: current, attachPermit: attach.permit }, true);
        }
        if (request.op === "status") {
          if (request.version !== version || run?.phase !== "settled" ||
              request.requestId !== run.requestId || request.token !== run.token) {
            return send(socket, { kind: "error", error: "no matching settled run" }, true);
          }
          const currentIdentity = identity(ctx);
          if (!matches(run.settledIdentity, currentIdentity)) {
            return send(socket, { kind: "error", error: "stale settled run" }, true);
          }
          return send(socket, receipt(run), true);
        }
        if (request.op !== "prompt-v4" || request.version !== version || typeof request.requestId !== "string" ||
            request.requestId.length === 0 || request.requestId.length > 256 ||
            typeof request.token !== "string" || !uuid.test(request.token) ||
            typeof request.text !== "string" || request.text.length === 0) {
          return send(socket, { kind: "error", error: "invalid input" }, true);
        }
        const expected = identity(ctx);
        if (!matches(request.expected, expected)) return send(socket, { kind: "error", error: "stale identity" }, true);
        if (!ctx.isIdle() || requestIds.has(request.requestId) || tokens.has(request.token) || (run && run.phase !== "settled")) {
          return send(socket, { kind: "error", error: "busy, stale or duplicate" }, true);
        }
        if (request.priorToken === null && request.attachPermit !== undefined) {
          if (!attach || request.attachPermit !== attach.permit || !matches(attach.identity, expected)) {
            return send(socket, { kind: "error", error: "stale attachment" }, true);
          }
        } else if (request.attachPermit === undefined && typeof request.priorToken === "string" && uuid.test(request.priorToken)) {
          if (!run || request.priorToken !== predecessor || !matches(run.settledIdentity, expected)) {
            return send(socket, { kind: "error", error: "stale attachment" }, true);
          }
        } else if (run || request.priorToken !== null || request.attachPermit !== undefined) {
          return send(socket, { kind: "error", error: "busy, stale or duplicate" }, true);
        }
        retireWrites();
        requestIds.add(request.requestId);
        tokens.add(request.token);
        run = { requestId: request.requestId, token: request.token, phase: "pending", prompt: request.text, expected };
        subscriber = socket;
        try {
          pi.sendMessage({
            customType: promptType, content: run.prompt, display: true, details: { token: run.token },
          }, { triggerTurn: true });
        } catch {
          interrupt(run);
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

  function retireWrites() {
    attach = undefined;
    predecessor = undefined;
  }

  pi.on("session_tree", (event) => {
    if (event.newLeafId !== event.oldLeafId) retireWrites();
  });

  pi.on("session_compact", retireWrites);

  function interrupt(request: Binding) {
    run = { requestId: request.requestId, token: request.token, phase: "unconfirmed" };
    subscriber?.end();
    subscriber = undefined;
  }

  pi.on("before_agent_start", (event, ctx) => {
    if (run?.phase !== "pending") return;
    if (event.messageType !== "custom" || !owns(event.message, run) || !matches(run.expected, identity(ctx))) {
      return interrupt(run);
    }
    run = { ...run, phase: "starting" };
  });

  pi.on("context", (event, ctx) => {
    const starting = run;
    if (starting?.phase !== "starting") return;
    const ownedEntry = ctx.sessionManager.getBranch().find((entry) => entry.type === "custom_message" && owns(entry, starting));
    if (!ownedEntry || !event.messages.some((message) => owns(message, starting)) ||
        !sameSession(starting.expected, identity(ctx))) return interrupt(starting);
    run = { ...starting, phase: "accepted", text: "", acceptedIdentity: starting.expected, entryId: ownedEntry.id };
    if (subscriber) send(subscriber, { kind: "accepted", ...binding(run) });
  });

  pi.on("message_start", (event) => {
    if (event.message.role !== "user" && event.message.role !== "custom") return;
    retireWrites();
    if (run?.phase === "accepted") interrupt(run);
  });

  pi.on("input", () => {
    if (run?.phase === "starting" || run?.phase === "accepted") interrupt(run);
  });

  pi.on("message_update", async (event) => {
    if (!run || run.phase !== "accepted") return;
    const update = event.assistantMessageEvent;
    if (update.type !== "text_delta") return;
    const remaining = limit - run.text.length;
    const text = update.delta.slice(0, remaining);
    run.text += text;
    if (text && subscriber) send(subscriber, { kind: "delta", ...binding(run), text });
  });

  pi.on("agent_settled", async (_event, ctx) => {
    if (run?.phase === "starting" || run?.phase === "pending") return interrupt(run);
    if (run?.phase !== "accepted") return;
    const settledIdentity = identity(ctx);
    const accepted = run;
    const stillOnBranch = ctx.sessionManager.getBranch().some((entry) =>
      entry.id === accepted.entryId && entry.type === "custom_message" && owns(entry, accepted),
    );
    if (!sameSession(run.acceptedIdentity, settledIdentity) || !stillOnBranch ||
        settledIdentity.leafId === null || settledIdentity.leafId === run.acceptedIdentity.leafId ||
        settledIdentity.leafId === accepted.entryId) return interrupt(run);
    run = { ...run, phase: "settled", settledIdentity };
    predecessor = run.token;
    if (subscriber) send(subscriber, receipt(run), true);
    subscriber = undefined;
  });

  pi.on("session_shutdown", async () => {
    for (const socket of sockets) socket.destroy();
    const bridge = server;
    server = undefined;
    if (bridge) await new Promise<void>((resolve) => bridge.close(() => resolve()));
  });
}
