import { createServer } from "node:http";

// The callback may return a status instead of the synthetic streaming reply.
export function createImageModel(onRequest) {
  return createServer(async (req, res) => {
    try {
      let body = "";
      for await (const chunk of req) {
        body += chunk;
        if (body.length > 1024 * 1024) throw new Error("request too large");
      }
      const status = await onRequest(JSON.parse(body), req);
      if (status) {
        res.writeHead(status, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ error: { message: "synthetic unavailable" } }));
        return;
      }
      res.writeHead(200, { "Content-Type": "text/event-stream" });
      for (const [delta, finish_reason] of [[{ role: "assistant", content: "Synthetic reply" }, null], [{}, "stop"]]) {
        res.write(`data: ${JSON.stringify({ id: "fixture", object: "chat.completion.chunk", created: 1,
          model: "fixture", choices: [{ index: 0, delta, finish_reason }] })}\n\n`);
      }
      res.end("data: [DONE]\n\n");
    } catch {
      res.writeHead(400); res.end();
    }
  });
}
