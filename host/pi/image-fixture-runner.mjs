// node host/pi/image-fixture-runner.mjs
// JSON lines on stdout; ready contains fixed loopback endpoints. SIGINT/SIGTERM stop the fixture.
import { createHash } from "node:crypto";
import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { createConnection, createServer } from "node:net";
import { join } from "node:path";
import { createImageModel } from "./image-fixture-model.mjs";
import { launchImageFixture } from "./image-fixture-launch.mjs";
import { identity } from "./image-fixture-wire.mjs";
import { closeFixtureServer, listenLoopback } from "./image-fixture-lifecycle.mjs";

if (process.argv.length !== 2) throw new Error("usage: image-fixture-runner.mjs");
const png = readFileSync(new URL("../../docs/evidence/176/probe.py", import.meta.url), "utf8")
  .match(/^PIXEL = "([^"]+)"/m)[1];
const root = mkdtempSync(join(process.env.HOME, ".ki-"));
const children = [];
const servers = [];
const sockets = new Set();
let nextConnection = 0;
const controller = new AbortController();
let stopping = false;
const emit = (event) => process.stdout.write(JSON.stringify(event) + "\n");

async function cleanup() {
  for (const socket of sockets) socket.destroy();
  const closing = servers.map(closeFixtureServer);
  for (const model of models) model.closeAllConnections();
  const results = await Promise.allSettled([...closing, ...children.map(stop => stop())]);
  const failures = results.filter(result => result.status === "rejected").map(result => result.reason);
  try { rmSync(root, { recursive: true, force: true }); } catch (error) { failures.push(error); }
  if (failures.length) throw new AggregateError(failures, "fixture cleanup failed");
}
const models = [];
const modelRequests = new Map();
function makeModel(target) {
  let requests = 0;
  const model = createImageModel(async (data, req) => {
    try {
      if (req.method !== "POST" || req.url !== "/v1/chat/completions") throw new Error("unexpected request");
      const users = data.messages.filter (message => message.role === "user");
      const latest = users.at(-1);
      const content = Array.isArray(latest?.content) ? latest.content : [];
      const images = content.filter(part => part.type === "image_url");
      if (images.length !== 1 || images[0].image_url?.url !== `data:image/png;base64,${png}`) throw new Error("unexpected image");
      const text = content.filter(part => part.type === "text").map(part => part.text).join("");
      const digest = value => createHash("sha256").update(value).digest("hex");
      requests++;
      modelRequests.set(target, requests);
      emit({ event: "model-request", target, count: requests, syntheticPng: true, caption: text, png,
        pngSha256: digest(Buffer.from(png, "base64")), captionSha256: digest(text) });
    } catch (error) {
      emit({ event: "model-rejected", target });
      throw error;
    }
  });
  models.push(model);
  servers.push(model);
  return model;
}

async function startup() {
  const targets = {};
  for (const name of ["image-a", "image-b", "unsupported", "lost-reply"]) {
    const targetRoot = mkdtempSync(`${root}/target-`);
    controller.signal.throwIfAborted();
    const start = await launchImageFixture({ root: targetRoot, model: makeModel(name), children, identity, signal: controller.signal });
    targets[name] = await start(name, { model: name === "unsupported" ? "text-only" : "fixture" });
  }
  const endpoints = {};
  for (const [name, target] of Object.entries(targets)) {
    controller.signal.throwIfAborted();
    const server = createServer((client) => {
      if (stopping) { client.destroy(); return; }
      const connection = ++nextConnection;
      const count = { frames: 0, imagePayloads: 0 };
      emit({ event: "frames", target: name, connection, ...count });
      const upstream = createConnection(target.path);
      sockets.add(client); sockets.add(upstream);
      let closed = false;
      const close = () => {
        if (closed) return;
        closed = true;
        client.destroy(); upstream.destroy(); sockets.delete(client); sockets.delete(upstream);
        emit({ event: "connection-closed", target: name, connection, ...count });
      };
      client.on("error", close); upstream.on("error", close);
      client.on("close", close); upstream.on("close", close);
      let input = "";
      client.setEncoding("utf8");
      client.on("data", (chunk) => {
        input += chunk;
        if (input.length > 1024 * 1024) return close();
        let newline;
        while ((newline = input.indexOf("\n")) !== -1) {
          const line = input.slice(0, newline + 1); input = input.slice(newline + 1);
          let frame;
          try { frame = JSON.parse(line); } catch { return close(); }
          count.frames++;
          if (frame.op === "image-prompt-v1" && Object.hasOwn(frame, "png")) count.imagePayloads++;
          emit({ event: "frames", target: name, connection, frames: count.frames, imagePayloads: count.imagePayloads });
          upstream.write(line);
        }
      });
      let buffer = "";
      let accepted = false;
      const initialRequests = modelRequests.get(name) ?? 0;
      upstream.setEncoding("utf8");
      upstream.on("data", (chunk) => {
        buffer += chunk;
        if (buffer.length > 1024 * 1024) return close();
        let newline;
        while ((newline = buffer.indexOf("\n")) !== -1) {
          const line = buffer.slice(0, newline + 1); buffer = buffer.slice(newline + 1);
          let kind;
          try { kind = JSON.parse(line).kind; } catch { return close(); }
          if (kind === "accepted") accepted = true;
          if (name === "lost-reply" && accepted && kind === "settled") {
            if ((modelRequests.get(name) ?? 0) <= initialRequests) {
              emit({ event: "error", message: "lost-reply settled without accepted image model request" });
              return close();
            }
            emit({ event: "receipt-suppressed", target: name, connection });
            return close();
          }
          if (name !== "lost-reply" || !accepted) client.write(line);
        }
      });
    });
    servers.push(server);
    await listenLoopback(server, controller.signal);
    endpoints[name] = { host: "127.0.0.1", port: server.address().port };
  }
  emit({ event: "ready", endpoints });
}

const started = startup();
async function stop(code) {
  if (stopping) return;
  stopping = true;
  controller.abort();
  try { await started; } catch { /* startup failure is reported by its handler */ }
  try {
    await cleanup();
    process.exitCode = code;
  } catch (error) {
    console.error(error);
    process.exitCode = 1;
  }
}
for (const signal of ["SIGINT", "SIGTERM"]) {
  process.once(signal, () => { void stop(signal === "SIGINT" ? 130 : 143); });
}
started.catch(error => {
  if (!stopping) {
    emit({ event: "error", message: "fixture startup failed" });
    console.error(error.message);
    void stop(1);
  }
});
