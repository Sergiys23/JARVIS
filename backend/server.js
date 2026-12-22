import express from "express";
import helmet from "helmet";
import rateLimit from "express-rate-limit";
import crypto from "node:crypto";

const app = express();
app.disable("x-powered-by");
app.use(helmet());
app.use(express.json({ limit: "32kb" }));

const PORT = Number(process.env.PORT || 8787);
const API_KEY = process.env.OPENAI_API_KEY;
const MODEL = process.env.OPENAI_MODEL;
const DEVICE_TOKEN = process.env.PROMETHEUS_DEVICE_TOKEN;

if (!API_KEY || !MODEL || !DEVICE_TOKEN || DEVICE_TOKEN.length < 32) {
  console.error("Configuration error: set OPENAI_API_KEY, OPENAI_MODEL and a 32+ character PROMETHEUS_DEVICE_TOKEN.");
  process.exit(1);
}

const limiter = rateLimit({
  windowMs: 60_000,
  limit: 20,
  standardHeaders: "draft-7",
  legacyHeaders: false
});
app.use("/v1/", limiter);

function safeEqual(a, b) {
  const left = Buffer.from(String(a));
  const right = Buffer.from(String(b));
  return left.length === right.length && crypto.timingSafeEqual(left, right);
}

function authenticate(req, res, next) {
  const header = req.get("authorization") || "";
  const supplied = header.startsWith("Bearer ") ? header.slice(7) : "";
  if (!safeEqual(supplied, DEVICE_TOKEN)) {
    return res.status(401).json({ error: "unauthorized" });
  }
  next();
}

app.get("/health", (_req, res) => {
  res.json({ status: "ok", service: "prometheus-backend", version: "0.1.0" });
});

app.post("/v1/respond", authenticate, async (req, res) => {
  const message = typeof req.body?.message === "string" ? req.body.message.trim() : "";
  const history = Array.isArray(req.body?.history) ? req.body.history : [];

  if (!message || message.length > 6000) {
    return res.status(400).json({ error: "message must contain 1..6000 characters" });
  }
  if (history.length > 12 || history.some(x =>
    !x || !["user", "assistant"].includes(x.role) ||
    typeof x.content !== "string" || x.content.length > 4000
  )) {
    return res.status(400).json({ error: "invalid history" });
  }

  const input = [
    ...history.map(({ role, content }) => ({ role, content })),
    { role: "user", content: message }
  ];

  try {
    const upstream = await fetch("https://api.openai.com/v1/responses", {
      method: "POST",
      headers: {
        "Authorization": `Bearer ${API_KEY}`,
        "Content-Type": "application/json"
      },
      body: JSON.stringify({
        model: MODEL,
        instructions: "Ти ПРОМЕТЕЙ, персональний AI-асистент користувача. Відповідай українською, чітко та природно. Ти не маєш прямого доступу до пристрою. Не стверджуй, що виконав дію, якщо її не виконав Android-клієнт і не повернув результат. Не проси паролі, коди підтвердження чи платіжні дані. Для будь-якої дії на пристрої формулюй чітку пропозицію, яку клієнт має перевірити за локальною політикою доступу.",
        input
      })
    });

    const data = await upstream.json();
    if (!upstream.ok) {
      console.error("OpenAI API error", upstream.status, data?.error?.type || "unknown");
      return res.status(502).json({ error: "ai_provider_error" });
    }

    const text = (data.output || [])
      .flatMap(item => item.content || [])
      .filter(part => part.type === "output_text")
      .map(part => part.text)
      .join("\n");

    return res.json({ text, response_id: data.id || null });
  } catch (error) {
    console.error("Request failed", error?.name || "Error");
    return res.status(502).json({ error: "upstream_unavailable" });
  }
});

app.listen(PORT, "0.0.0.0", () => {
  console.log(`PROMETHEUS backend listening on port ${PORT}`);
});
