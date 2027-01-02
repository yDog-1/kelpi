import { execFileSync } from "node:child_process";
import { randomUUID } from "node:crypto";
import { once } from "node:events";
import { chmodSync, lstatSync, mkdirSync, readFileSync, unlinkSync } from "node:fs";
import { createConnection, createServer, type Server, type Socket } from "node:net";
import { crc32, inflateSync } from "node:zlib";
import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";

type ProcessIdentity = { pid: number; startTicks: string };
type Identity = ProcessIdentity & { sessionId: string; leafId: string | null };
type Binding = { requestId: string; token: string };
type TextPrompt = { kind: "text"; text: string };
type ImagePart = { type: "image"; mimeType: "image/png"; data: string };
type ImageModel = NonNullable<ExtensionContext["model"]>;
type ImagePrompt = { kind: "image"; part: ImagePart; png: string; caption: string; model: ImageModel; epoch: number };
type Prompt = TextPrompt | ImagePrompt;
type Attachment = { identity: Identity; permit: string };
type PreparedImage = {
  attachment: Attachment;
  model: ImageModel;
  epoch: number;
  confirmation: string;
  expires: number;
};
type ImageReceipt = { userEntryId: string; assistantEntryId: string };
type InterruptedImage = "awaiting-settlement" | "ended";
type Run = Binding & (
  | { phase: "pending" | "image-input" | "starting"; prompt: Prompt; expected: Identity }
  | { phase: "image-recording"; prompt: ImagePrompt; expected: Identity; message: object }
  | { phase: "unconfirmed"; imageTurn?: InterruptedImage }
  | { phase: "accepted"; prompt: Prompt; text: string; truncated: boolean; acceptedIdentity: Identity;
      entryId: string; assistantEntryId?: string }
  | { phase: "settled"; text: string; acceptedIdentity: Identity; settledIdentity: Identity; image?: ImageReceipt }
);

const version = 4;
// Keep this literal valid JSON: the Android build packages the baseline capabilities.
// Optional, live capabilities must be discovered on the selected endpoint.
const capabilities = {
  "identity": "kelpi-streamlocal-v1",
  "prompt-v4": "prompt-v4",
  "status": "settlement-v4",
  "activity": "pi-activity-v1",
  "history-v1": "branch-page-v1"
};
const promptType = "kelpi-s02-prompt";
const imageOp = "image-prompt-v1";
const imageSelectionMs = 30_000;
const imageCaptionBytes = 1024;
const imageBytes = 40 * 1024;
const imageDimension = 1024;
const pngSignature = Buffer.from("89504e470d0a1a0a", "hex");
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

const limit = 64 * 1024;
const maxRecord = 6 * limit + 4096;
const historyPageSize = 16;
const historyEntryBytes = 12 * 1024;

function historyEntry(entry: ReturnType<ExtensionContext["sessionManager"]["getBranch"]>[number]) {
  const { id, type } = entry;
  const omitted = { id, type: "omitted" };
  let row: object = { id, type };
  if (entry.type === "message") {
    const { role, content } = entry.message as { role: string; content: unknown };
    if (role !== "user" && role !== "assistant" && role !== "toolResult") return omitted;
    const blocks = Array.isArray(content) ? content.map((block: unknown) => {
      if (!record(block)) return { type: "omitted" };
      if (block.type === "text") return { type: "text", text: block.text };
      if (block.type === "toolCall") return { type: "toolCall", name: block.name, arguments: block.arguments };
      return { type: "omitted" };
    }) : content;
    const toolName = "toolName" in entry.message ? entry.message.toolName : undefined;
    row = { id, type, message: { role, content: blocks, toolName } };
  } else if (entry.type === "custom_message") {
    row = entry.customType === promptType && typeof entry.content === "string"
      ? { id, type, customType: promptType, content: entry.content } : omitted;
  }
  return Buffer.byteLength(JSON.stringify(row)) <= historyEntryBytes ? row : omitted;
}

function hasCode(error: unknown, code: string): boolean {
  return error instanceof Error && "code" in error && error.code === code;
}

function selfStatFields(): string[] {
  const stat = readFileSync("/proc/self/stat", "utf8");
  // The command name may contain spaces and closing parentheses.
  const endOfName = stat.lastIndexOf(") ");
  if (!stat.startsWith(`${process.pid} (`) || endOfName < 0) throw new Error("Invalid /proc/self/stat");
  return stat.slice(endOfName + 2).split(" ");
}

function linuxProcessIdentity(): ProcessIdentity {
  const startTicks = selfStatFields()[19]; // Field 22: starttime.
  if (startTicks === undefined || !/^\d+$/.test(startTicks)) throw new Error("Cannot read Pi process start time");
  return { pid: process.pid, startTicks };
}

function isForegroundGroupLeader(): boolean {
  try {
    // The suffix starts at field 3. Check pgrp (5), tty_nr (7), and tpgid (8).
    const [, , group, , tty, foreground] = selfStatFields();
    const pid = String(process.pid);
    return group === pid && foreground === pid && tty !== undefined && /^-?[1-9]\d*$/.test(tty);
  } catch {
    return false;
  }
}

function runtimeSocketPath(uid: number, pid: number): string {
  // Use the account database, not the Pi process environment. The SSH verifier uses the same layout.
  const record = execFileSync("getent", ["passwd", String(uid)], { timeout: 5_000, maxBuffer: 8_192 });
  const [, , accountUid, , , home] = new TextDecoder("utf-8", { fatal: true }).decode(record).split(":");
  const parts = home?.slice(1).split("/");
  if (accountUid !== String(uid) || home === undefined || parts === undefined || !home.startsWith("/") ||
      /[\x00-\x1f\x7f]/.test(home) || parts.some((part) => part === "" || part === "." || part === "..")) {
    throw new Error("Expected an absolute account home for Kelpi Pi bridge");
  }
  const dir = `${home}/.kelpi-pi`;
  const path = `${dir}/${pid}.sock`;
  if (Buffer.byteLength(path) > 107) throw new Error("Kelpi Pi bridge socket path is too long");

  // Check from the root down so another account cannot replace a checked entry before the bind.
  let ancestor = "";
  let info = lstatSync("/");
  if (!info.isDirectory() || info.uid !== 0 || (info.mode & 0o022) !== 0) throw new Error("Unsafe root directory");
  for (const part of parts) {
    ancestor += `/${part}`;
    info = lstatSync(ancestor);
    if (!info.isDirectory() || (info.uid !== 0 && info.uid !== uid) || (info.mode & 0o022) !== 0) {
      throw new Error(`Unsafe ancestor for Kelpi Pi bridge: ${ancestor}`);
    }
  }
  if (info.uid !== uid) throw new Error(`Expected an owned home for Kelpi Pi bridge: ${home}`);
  try {
    mkdirSync(dir, { mode: 0o700 });
  } catch (error) {
    if (!hasCode(error, "EEXIST")) throw error;
  }
  info = lstatSync(dir);
  if (!info.isDirectory() || info.uid !== uid || (info.mode & 0o7777) !== 0o700) {
    throw new Error(`Expected an owned mode-0700 runtime directory: ${dir}`);
  }
  return path;
}

async function clearStaleSocket(path: string, uid: number) {
  let before;
  try {
    before = lstatSync(path);
  } catch (error) {
    if (hasCode(error, "ENOENT")) return;
    throw error;
  }
  if (!before.isSocket() || before.uid !== uid) throw new Error(`Not an owned socket: ${path}`);

  const probe = createConnection(path);
  probe.setTimeout(1000, () => probe.destroy(new Error(`Timed out checking ${path}`)));
  try {
    await once(probe, "connect");
    throw new Error(`Kelpi Pi bridge already listening at ${path}`);
  } catch (error) {
    if (!hasCode(error, "ECONNREFUSED")) throw error;
  } finally {
    probe.destroy();
  }

  // A bound socket that is not listening yet can also refuse a connection.
  const bound = readFileSync("/proc/net/unix", "utf8").split("\n").some((line) => line.endsWith(` ${path}`));
  const current = lstatSync(path);
  if (bound || current.dev !== before.dev || current.ino !== before.ino) {
    throw new Error(`Kelpi Pi bridge socket is bound or changed: ${path}`);
  }
  unlinkSync(path);
}

async function listen(bridge: Server, path: string) {
  const listening = once(bridge, "listening");
  const mask = process.umask(0o177);
  try {
    bridge.listen(path);
  } finally {
    process.umask(mask);
  }
  await listening;
  chmodSync(path, 0o600);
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
    settledIdentity: run.settledIdentity, text: run.text, image: run.image,
  };
}

function imagePart(value: unknown, png: string): boolean {
  return record(value) && value.type === "image" && value.mimeType === "image/png" && value.data === png;
}

function owns(message: unknown, { prompt, token }: Binding & { prompt: Prompt }): boolean {
  if (!record(message)) return false;
  if (prompt.kind === "text") {
    return message.customType === promptType && message.content === prompt.text &&
      record(message.details) && message.details.token === token;
  }
  if (message.role !== "user" || !Array.isArray(message.content)) return false;
  const [first, second] = message.content;
  return message.content.length === 2 && record(first) && first.type === "text" && first.text === prompt.caption &&
    imagePart(second, prompt.png);
}

function imageInputMatches(text: string, images: readonly unknown[] | undefined, prompt: ImagePrompt): boolean {
  return text === prompt.caption && images?.length === 1 && images[0] === prompt.part && imagePart(images[0], prompt.png);
}

// Deliberately accept only a small, metadata-free PNG subset. Validate the entire
// file, including the bounded decompressed scanlines, before Pi sees any bytes.
function validPng(png: string): boolean {
  if (png.length > Math.ceil(imageBytes / 3) * 4) return false;
  const bytes = Buffer.from(png, "base64");
  if (bytes.length > imageBytes || bytes.toString("base64") !== png ||
      !bytes.subarray(0, 8).equals(pngSignature)) return false;
  const chunks: Buffer[] = [];
  let stride = 0;
  let height = 0;
  for (let offset = 8; offset + 12 <= bytes.length;) {
    const length = bytes.readUInt32BE(offset);
    const end = offset + 12 + length;
    if (end > bytes.length || crc32(bytes.subarray(offset + 4, end - 4)) !== bytes.readUInt32BE(end - 4)) return false;
    const type = bytes.subarray(offset + 4, offset + 8).toString("latin1");
    const data = bytes.subarray(offset + 8, end - 4);
    if (offset === 8) {
      if (type !== "IHDR" || length !== 13) return false;
      const width = data.readUInt32BE(0);
      height = data.readUInt32BE(4);
      const [depth, color, compression, filter, interlace] = data.subarray(8);
      if (!width || !height || width > imageDimension || height > imageDimension || depth !== 8 ||
          (color !== 2 && color !== 6) || compression !== 0 || filter !== 0 || interlace !== 0) return false;
      stride = 1 + width * (color === 2 ? 3 : 4);
    } else if (type === "IDAT") {
      chunks.push(data);
    } else if (type === "IEND" && length === 0 && end === bytes.length && chunks.length) {
      try {
        const packed = Buffer.concat(chunks);
        const size = stride * height;
        const { buffer, engine } = inflateSync(packed, { maxOutputLength: size, info: true });
        if (buffer.length !== size || engine.bytesWritten !== packed.length) return false;
        for (let row = 0; row < size; row += stride) if (buffer[row] > 4) return false;
        return true;
      } catch {
        return false;
      }
    } else return false;
    offset = end;
  }
  return false;
}

export default function (pi: ExtensionAPI) {
  // Per-process, operator-controlled opt-in, never enabled by a socket request.
  registerBridge(pi, process.env.KELPI_PI_IMAGE_INPUT === imageOp ? { kind: "installed" } : undefined);
}

export function registerBridge(pi: ExtensionAPI, images?: { kind: "installed" } | { kind: "fixture"; png: string }) {
  function compatibleModel(ctx: ExtensionContext) {
    const model = ctx.model;
    if (!images || typeof pi.sendUserMessage !== "function" || typeof ctx.hasPendingMessages !== "function" ||
        typeof ctx.abort !== "function" || model?.api !== "openai-completions" || !Array.isArray(model.input) ||
        !model.input.includes("text") || !model.input.includes("image") || typeof model.baseUrl !== "string") return;
    const url = URL.parse(model.baseUrl);
    if (!url || url.username || url.password) return;
    const loopback = /^http:\/\/127\.0\.0\.1:\d+\/v1\/?$/.test(model.baseUrl) && url.port !== "0";
    if (images.kind === "fixture") return loopback && model.provider === "loopback" ? model : undefined;
    if (loopback || url.protocol === "https:") return model;
  }
  let server: Server | undefined;
  let owner: ProcessIdentity | undefined;
  let run: Run | undefined;
  let attach: Attachment | undefined;
  let predecessor: string | undefined;
  let historyEpoch = randomUUID();
  let imageEpoch = 0;
  let subscriber: Socket | undefined;
  let waitingForInput = false;
  let completedTurn = false;
  let settlement: { identity: Identity; completed: boolean } | undefined;
  const requestIds = new Set<string>();
  const tokens = new Set<string>();
  const sockets = new Set<Socket>();

  function currentIdentity(ctx: ExtensionContext): Identity {
    if (!owner) throw new Error("Kelpi Pi bridge is not started");
    return {
      ...owner,
      sessionId: ctx.sessionManager.getSessionId(),
      leafId: ctx.sessionManager.getLeafId(),
    };
  }

  function imageModel(ctx: ExtensionContext, terminal: string | undefined) {
    const model = compatibleModel(ctx);
    if (model && terminal && !waitingForInput && !ctx.hasPendingMessages() && isForegroundGroupLeader()) return model;
  }

  function currentImageTarget(ctx: ExtensionContext, prompt: ImagePrompt) {
    return !waitingForInput && compatibleModel(ctx) === prompt.model && prompt.epoch === imageEpoch && isForegroundGroupLeader();
  }

  function begin(socket: Socket, id: Binding, prompt: Prompt, expected: Identity) {
    retireWrites();
    requestIds.add(id.requestId);
    tokens.add(id.token);
    const pending: Run = { ...id, phase: "pending", prompt, expected };
    run = pending;
    subscriber = socket;
    try {
      if (prompt.kind === "text") {
        pi.sendMessage({
          customType: promptType, content: prompt.text, display: true, details: { token: id.token },
        }, { triggerTurn: true });
      } else {
        pi.sendUserMessage([{ type: "text", text: prompt.caption }, prompt.part], { expandPromptTemplates: false });
      }
    } catch {
      interrupt(pending);
    }
  }

  function canStart(kind: Prompt["kind"], ctx: ExtensionContext) {
    if (!ctx.isIdle()) return false;
    if (!run || run.phase === "settled") return true;
    // Pi being idle after a failed image does not confirm delivery. Keep the
    // old binding spent and require fresh text attachment, not continuation.
    return kind === "text" && run.phase === "unconfirmed" && run.imageTurn === "ended" &&
      !waitingForInput && !ctx.hasPendingMessages();
  }

  function conflicting(id: Binding, kind: Prompt["kind"], ctx: ExtensionContext) {
    return !canStart(kind, ctx) || requestIds.has(id.requestId) || tokens.has(id.token);
  }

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
    if (server) return;
    const uid = process.geteuid?.();
    if (process.platform !== "linux" || uid === undefined) return;
    const processIdentity = linuxProcessIdentity();
    const terminal = process.env.HC_TERMINAL_ID || undefined;
    const socketPath = runtimeSocketPath(uid, processIdentity.pid);
    await clearStaleSocket(socketPath, uid);
    owner = processIdentity;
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
      let prepared: PreparedImage | undefined;
      socket.on("data", (chunk: Buffer) => {
        if (handled) return;
        if (input.length + chunk.length > limit) {
          handled = true;
          return send(socket, { kind: "error", error: "input too large" }, true);
        }
        input = Buffer.concat([input, chunk]);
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
        if (!record(request) || request.version !== version) {
          return send(socket, { kind: "error", error: "invalid input" }, true);
        }
        if (prepared) {
          const selection = prepared;
          prepared = undefined;
          if (request.op === "image-cancel-v1" && Object.keys(request).length === 2) {
            return send(socket, { kind: "image-canceled", version }, true);
          }
          const { requestId, token, png, caption = "" } = request;
          if (request.op !== imageOp || typeof png !== "string" ||
              (images?.kind === "fixture" && png !== images.png) ||
              typeof caption !== "string" || Buffer.byteLength(caption) > imageCaptionBytes || /[\uD800-\uDFFF\0]/u.test(caption) ||
              typeof requestId !== "string" || !uuid.test(requestId) || typeof token !== "string" || !uuid.test(token) ||
              request.confirmation !== selection.confirmation ||
              Object.keys(request).some((key) => !["op", "version", "confirmation", "requestId", "token", "png", "caption"].includes(key))) {
            return send(socket, { kind: "error", error: "invalid image input" }, true);
          }
          const expected = currentIdentity(ctx);
          const id = { requestId, token };
          if (performance.now() >= selection.expires || attach !== selection.attachment || selection.epoch !== imageEpoch ||
              selection.model !== imageModel(ctx, terminal) || !matches(selection.attachment.identity, expected)) {
            return send(socket, { kind: "error", error: "stale image selection" }, true);
          }
          if (conflicting(id, "image", ctx)) {
            return send(socket, { kind: "error", error: "busy, stale or duplicate" }, true);
          }
          if (!validPng(png)) return send(socket, { kind: "error", error: "invalid image input" }, true);
          return begin(socket, id, {
            kind: "image", part: { type: "image", mimeType: "image/png", data: png }, png, caption,
            model: selection.model, epoch: selection.epoch,
          }, expected);
        }
        if (request.op === "image-prepare-v1") {
          const current = currentIdentity(ctx);
          const model = imageModel(ctx, terminal);
          if (!model || !canStart("image", ctx) || !attach ||
              request.terminal !== terminal || !matches(request.expected, current) ||
              !matches(attach.identity, current) || request.attachPermit !== attach.permit ||
              Object.keys(request).some((key) => !["op", "version", "terminal", "expected", "attachPermit"].includes(key))) {
            return send(socket, { kind: "error", error: "image input unavailable" }, true);
          }
          prepared = {
            model, attachment: attach, epoch: imageEpoch,
            confirmation: randomUUID(), expires: performance.now() + imageSelectionMs,
          };
          handled = false;
          input = Buffer.alloc(0);
          return send(socket, { kind: "image-prepared", version, confirmation: prepared.confirmation });
        }
        if (request.op === "identity") {
          const current = currentIdentity(ctx);
          const idle = ctx.isIdle();
          const activity = waitingForInput ? "needs_input" : !idle ? "working"
            : settlement && matches(settlement.identity, current) ? (settlement.completed ? "done" : "unknown") : "idle";
          const hello = { kind: "identity", bridge: "kelpi-streamlocal-v1", version, terminal, identity: current, activity, capabilities };
          if (!canStart("text", ctx)) return send(socket, hello, true);
          if (!attach || !matches(attach.identity, current)) attach = { identity: current, permit: randomUUID() };
          return send(socket, {
            ...hello, attachPermit: attach.permit,
            capabilities: canStart("image", ctx) && imageModel(ctx, terminal)
              ? { ...capabilities, [imageOp]: imageOp } : capabilities,
          }, true);
        }
        if (request.op === "history-v1") {
          const current = currentIdentity(ctx);
          if (!record(request.expected) || !sameSession(request.expected, current) || request.terminal !== terminal) {
            return send(socket, { kind: "history-changed" }, true);
          }
          let branch = ctx.sessionManager.getBranch();
          // The prompt stream owns an admitted turn's reply until it settles. Do not
          // show committed intermediate assistant/tool messages alongside that stream.
          if (run?.phase === "accepted") {
            const entryId = run.entryId;
            const promptIndex = branch.findIndex((entry) => entry.id === entryId);
            if (promptIndex >= 0) branch = branch.slice(0, promptIndex + 1);
          }
          const cursor = request.cursor;
          let from = Math.max(0, branch.length - historyPageSize);
          let until = branch.length;
          if (cursor !== undefined) {
            if (!record(cursor) || cursor.epoch !== historyEpoch ||
                (cursor.anchor !== null && typeof cursor.anchor !== "string")) {
              return send(socket, { kind: "history-changed" }, true);
            }
            const index = cursor.anchor === null ? -1 : branch.findIndex((entry) => entry.id === cursor.anchor);
            if (index < 0 && cursor.anchor !== null) return send(socket, { kind: "history-changed" }, true);
            if (request.direction === "older" && index >= 0 && branch.some((entry) => entry.id === cursor.tail)) {
              until = index;
              from = Math.max(0, until - historyPageSize);
            } else if (request.direction === "newer") {
              from = index + 1;
              until = Math.min(from + historyPageSize, branch.length);
            } else {
              return send(socket, { kind: "history-changed" }, true);
            }
          }
          return send(socket, {
            kind: "history", epoch: historyEpoch, identity: current, terminal,
            entries: branch.slice(from, until).map(historyEntry), older: from > 0, newer: until < branch.length,
          }, true);
        }
        if (request.op === "status") {
          if (run?.phase !== "settled" || request.requestId !== run.requestId || request.token !== run.token) {
            return send(socket, { kind: "error", error: "no matching settled run" }, true);
          }
          if (!matches(run.settledIdentity, currentIdentity(ctx))) {
            return send(socket, { kind: "error", error: "stale settled run" }, true);
          }
          return send(socket, receipt(run), true);
        }
        if (request.op !== "prompt-v4" || typeof request.requestId !== "string" ||
            request.requestId.length === 0 || request.requestId.length > 256 ||
            typeof request.token !== "string" || !uuid.test(request.token) ||
            typeof request.text !== "string" || request.text.length === 0 ||
            (request.requireForeground !== undefined && typeof request.requireForeground !== "boolean")) {
          return send(socket, { kind: "error", error: "invalid input" }, true);
        }
        const expected = currentIdentity(ctx);
        if (!matches(request.expected, expected)) return send(socket, { kind: "error", error: "stale identity" }, true);
        const id = { requestId: request.requestId, token: request.token };
        if (conflicting(id, "text", ctx)) {
          return send(socket, { kind: "error", error: "busy, stale or duplicate" }, true);
        }
        const attached = request.priorToken === null && attach !== undefined &&
          request.attachPermit === attach.permit && matches(attach.identity, expected);
        const continuing = request.attachPermit === undefined && typeof request.priorToken === "string" &&
          request.priorToken === predecessor && run?.phase === "settled" && matches(run.settledIdentity, expected);
        if (!attached && !continuing) return send(socket, { kind: "error", error: "stale attachment" }, true);
        if (request.requireForeground === true && !isForegroundGroupLeader()) {
          return send(socket, { kind: "error", error: "not foreground" }, true);
        }
        begin(socket, id, { kind: "text", text: request.text }, expected);
      });
    });
    try {
      await listen(bridge, socketPath);
    } catch (error) {
      if (bridge.listening) await new Promise<void>((resolve) => bridge.close(() => resolve()));
      throw error;
    }
    bridge.on("error", (error) => {
      if (ctx.hasUI) ctx.ui.notify(`Kelpi Pi bridge: ${error.message}`, "warning");
    });
    server = bridge;
  });

  function retireWrites() {
    attach = undefined;
    predecessor = undefined;
  }

  pi.on("session_tree", (event) => {
    if (event.newLeafId !== event.oldLeafId) {
      settlement = undefined;
      historyEpoch = randomUUID();
      retireWrites();
    }
  });

  pi.on("model_select", () => { imageEpoch++; });

  pi.on("session_compact", () => {
    settlement = undefined;
    imageEpoch++;
    retireWrites();
  });

  pi.on("ui_prompt_start", () => { waitingForInput = true; imageEpoch++; });
  pi.on("ui_prompt_end", () => { waitingForInput = false; });

  pi.on("agent_start", () => {
    settlement = undefined;
    completedTurn = false;
  });

  pi.on("turn_end", (event) => {
    completedTurn = event.outcome === "completed" && event.toolResults.length === 0;
    if (completedTurn && run?.phase === "accepted" && run.prompt.kind === "image") {
      run.assistantEntryId = event.messageEntryId;
    }
  });

  function interrupt(request: Run, imageState: InterruptedImage | "refused-before-turn" = "awaiting-settlement") {
    const refused = imageState === "refused-before-turn";
    const imageTurn = "prompt" in request && request.prompt.kind === "image"
      ? refused ? "ended" : imageState : undefined;
    run = { requestId: request.requestId, token: request.token, phase: "unconfirmed", imageTurn };
    if (subscriber && refused) send(subscriber, { kind: "error", error: "stale image selection" }, true);
    else subscriber?.end();
    subscriber = undefined;
  }

  function abortImage(request: Run, ctx: ExtensionContext) {
    ctx.abort();
    interrupt(request);
  }

  pi.on("before_agent_start", (event, ctx) => {
    if (run?.phase !== "pending" && run?.phase !== "image-input") return;
    if (run.prompt.kind === "image") {
      const prompt = run.prompt;
      if (event.messageType !== "user" || !event.images?.includes(prompt.part)) return interrupt(run);
      if (run.phase !== "image-input" || !currentImageTarget(ctx, prompt) ||
          !imageInputMatches(event.prompt, event.images, prompt) || !matches(run.expected, currentIdentity(ctx))) {
        return abortImage(run, ctx);
      }
    } else if (event.messageType !== "custom" || !owns(event.message, run) || !matches(run.expected, currentIdentity(ctx))) {
      return interrupt(run);
    }
    run = { ...run, phase: "starting" };
  });

  pi.on("context", (event, ctx) => {
    const starting = run;
    if (starting?.phase === "accepted" && starting.prompt.kind === "image") return abortImage(starting, ctx);
    if (starting?.phase !== "starting" && starting?.phase !== "image-recording") return;
    const branch = ctx.sessionManager.getBranch();
    let entryId: string;
    if (starting.phase === "image-recording") {
      const selectedLeaf = starting.expected.leafId;
      const parent = branch.findIndex((entry) => entry.id === selectedLeaf);
      const index = branch.findIndex((entry) => entry.type === "message" && entry.message === starting.message);
      if ((selectedLeaf !== null && parent < 0) || index <= parent || !currentImageTarget(ctx, starting.prompt) ||
          !sameSession(starting.expected, currentIdentity(ctx)) ||
          !owns(event.messages.findLast((message) => message.role === "user"), starting)) {
        return abortImage(starting, ctx);
      }
      entryId = branch[index].id;
    } else {
      if (starting.prompt.kind === "image") return abortImage(starting, ctx);
      const entry = branch.find((entry) => entry.type === "custom_message" && owns(entry, starting));
      if (!entry || !event.messages.some((message) => owns(message, starting)) ||
          !sameSession(starting.expected, currentIdentity(ctx))) return interrupt(starting);
      entryId = entry.id;
    }
    run = {
      requestId: starting.requestId, token: starting.token, phase: "accepted", prompt: starting.prompt, text: "", truncated: false,
      acceptedIdentity: starting.expected, entryId,
    };
    if (subscriber) send(subscriber, {
      kind: "accepted", ...binding(run), userEntryId: starting.phase === "image-recording" ? entryId : undefined,
    });
  });

  pi.on("message_start", (event, ctx) => {
    if (event.message.role !== "user" && event.message.role !== "custom") return;
    retireWrites();
    if (run?.phase === "starting" && run.prompt.kind === "image") {
      if (!owns(event.message, run)) return abortImage(run, ctx);
      run = { ...run, phase: "image-recording", prompt: run.prompt, message: event.message };
    } else if (run?.phase === "image-recording") abortImage(run, ctx);
    else if (run?.phase === "accepted") interrupt(run);
  });

  pi.on("input", (event, ctx) => {
    if (run?.phase === "pending" && run.prompt.kind === "image") {
      if (event.source !== "extension" || !event.images?.includes(run.prompt.part)) return;
      if (event.streamingBehavior !== undefined || !currentImageTarget(ctx, run.prompt) ||
          !imageInputMatches(event.text, event.images, run.prompt) || !matches(run.expected, currentIdentity(ctx))) {
        // This consumes the owned input before Pi can start a turn, so there
        // is no agent_settled event to wait for on this refusal path.
        interrupt(run, "refused-before-turn");
        return { action: "handled" };
      }
      run = { ...run, phase: "image-input" };
    } else if ((run?.phase === "starting" || run?.phase === "accepted") && run.prompt.kind === "text") interrupt(run);
  });

  pi.on("message_update", async (event) => {
    if (run?.phase !== "accepted" || run.truncated) return;
    const update = event.assistantMessageEvent;
    if (update.type !== "text_delta") return;
    let remaining = limit - run.text.length;
    if (update.delta.length > remaining) {
      run.truncated = true;
      if ((update.delta.codePointAt(remaining - 1) ?? 0) > 0xffff) remaining--;
    }
    const text = update.delta.slice(0, remaining);
    run.text += text;
    if (text && subscriber) send(subscriber, { kind: "delta", ...binding(run), text });
  });

  pi.on("agent_settled", async (event, ctx) => {
    const settledIdentity = currentIdentity(ctx);
    settlement = { identity: settledIdentity, completed: !event.aborted && completedTurn };
    if (!run || run.phase === "settled") return;
    if (run.phase === "unconfirmed") {
      if (run.imageTurn === "awaiting-settlement") run.imageTurn = "ended";
      return;
    }
    if (run.phase !== "accepted") return interrupt(run, "ended");
    const accepted = run;
    const branch = ctx.sessionManager.getBranch();
    const entryIndex = branch.findIndex((entry) => {
      if (entry.id !== accepted.entryId) return false;
      return entry.type === "custom_message" && owns(entry, accepted) || entry.type === "message" && owns(entry.message, accepted);
    });
    if (!sameSession(run.acceptedIdentity, settledIdentity) || entryIndex < 0 ||
        settledIdentity.leafId === null || settledIdentity.leafId === run.acceptedIdentity.leafId ||
        settledIdentity.leafId === accepted.entryId) return interrupt(accepted, "ended");
    let image: ImageReceipt | undefined;
    if (accepted.prompt.kind === "image") {
      const { assistantEntryId } = accepted;
      const replyIndex = branch.findIndex((entry) => entry.id === assistantEntryId &&
        entry.type === "message" && entry.message.role === "assistant");
      if (!settlement.completed || assistantEntryId === undefined || replyIndex <= entryIndex) return interrupt(accepted, "ended");
      image = { userEntryId: accepted.entryId, assistantEntryId };
    }
    run = { requestId: accepted.requestId, token: accepted.token, text: accepted.text,
      acceptedIdentity: accepted.acceptedIdentity, phase: "settled", settledIdentity, image };
    predecessor = run.token;
    if (subscriber) send(subscriber, receipt(run), true);
    subscriber = undefined;
  });

  pi.on("session_shutdown", async () => {
    for (const socket of sockets) socket.destroy();
    const bridge = server;
    server = undefined;
    if (bridge) await new Promise<void>((resolve) => bridge.close(() => resolve()));
    owner = undefined;
    run = undefined;
    subscriber = undefined;
    waitingForInput = false;
    completedTurn = false;
    settlement = undefined;
    retireWrites();
    requestIds.clear();
    tokens.clear();
  });
}
