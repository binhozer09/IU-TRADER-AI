import base64
import json
import math
import os
import time
import uuid
from datetime import datetime, timezone
from urllib.request import Request as UrlRequest, urlopen
from urllib.error import HTTPError, URLError
from collections import defaultdict, deque
from typing import Literal

from fastapi import FastAPI, HTTPException, Request
from pydantic import BaseModel, Field, field_validator

app = FastAPI(title="IU TRADER AI — Cloud Technical Engine", version="2.0.0")
WINDOW_SECONDS = 60
MAX_REQUESTS_PER_WINDOW = int(os.getenv("RATE_LIMIT_PER_MINUTE", "45"))
_DIAG_MAX_REQUESTS = int(os.getenv("DIAGNOSTICS_RATE_LIMIT_PER_MINUTE", "8"))
_diag_requests: dict[str, deque[float]] = defaultdict(deque)
_requests: dict[str, deque[float]] = defaultdict(deque)


class Candle(BaseModel):
    open: float
    high: float
    low: float
    close: float
    body: float = 0
    upperWick: float = 0
    lowerWick: float = 0

    @field_validator("open", "high", "low", "close", "body", "upperWick", "lowerWick")
    @classmethod
    def finite_values(cls, value: float) -> float:
        if not math.isfinite(value) or abs(value) > 1e12:
            raise ValueError("invalid candle value")
        return value


class AnalyzeRequest(BaseModel):
    schema_version: Literal["iu-trader-features-v1"] = Field(alias="schema")
    source: Literal["visual_estimate"]
    timeframe: str = Field(min_length=1, max_length=24)
    localSignal: str = Field(max_length=32)
    localTrend: str = Field(max_length=80)
    localConfirmation: str = Field(max_length=120)
    rsi: float = Field(ge=0, le=100)
    candles: list[Candle] = Field(min_length=35, max_length=60)


def limit_request(request: Request) -> None:
    key = request.client.host if request.client else "unknown"
    now = time.monotonic()
    bucket = _requests[key]
    while bucket and now - bucket[0] > WINDOW_SECONDS:
        bucket.popleft()
    if len(bucket) >= MAX_REQUESTS_PER_WINDOW:
        raise HTTPException(status_code=429, detail="Limite temporário de análises atingido.")
    bucket.append(now)


def ema(values: list[float], period: int) -> list[float]:
    if not values:
        return []
    alpha = 2.0 / (period + 1.0)
    result = [values[0]]
    for value in values[1:]:
        result.append(alpha * value + (1.0 - alpha) * result[-1])
    return result


def rsi_value(closes: list[float], period: int = 14) -> float:
    changes = [closes[i] - closes[i - 1] for i in range(1, len(closes))]
    recent = changes[-period:]
    gains = sum(max(v, 0.0) for v in recent) / period
    losses = sum(max(-v, 0.0) for v in recent) / period
    if losses == 0:
        return 100.0 if gains > 0 else 50.0
    return 100.0 - 100.0 / (1.0 + gains / losses)


def analyze_features(data: AnalyzeRequest) -> dict:
    candles = data.candles
    for c in candles:
        if c.high < max(c.open, c.close) or c.low > min(c.open, c.close) or c.high <= c.low:
            raise HTTPException(status_code=422, detail="Candles inconsistentes; refaça a calibração visual.")
    closes = [c.close for c in candles]
    ranges = [c.high - c.low for c in candles]
    if any(not math.isfinite(v) for v in closes + ranges):
        raise HTTPException(status_code=422, detail="Dados visuais inválidos.")
    fast = ema(closes, 12)
    slow = ema(closes, 26)
    macd_line = [a - b for a, b in zip(fast, slow)]
    signal_line = ema(macd_line, 9)
    macd_hist = macd_line[-1] - signal_line[-1]
    avg_range = sum(ranges[-14:]) / 14
    if avg_range <= 1e-12:
        return {"validated": False, "note": "Amplitude insuficiente para avaliar o mercado.", "confidence": 0,
                "direction": "NEUTRAL", "source": "server_quant_model"}
    rsi = rsi_value(closes)
    ema_fast, ema_slow = fast[-1], slow[-1]
    trend_up = ema_fast > ema_slow and closes[-1] > ema_fast
    trend_down = ema_fast < ema_slow and closes[-1] < ema_fast
    momentum_up = macd_hist > 0
    momentum_down = macd_hist < 0

    last = candles[-1]
    candle_range = max(last.high - last.low, 1e-12)
    body_ratio = abs(last.close - last.open) / candle_range
    bullish = last.close > last.open
    bearish = last.close < last.open
    lower_rejection = last.lowerWick > max(last.upperWick, abs(last.close-last.open)) * 1.4
    upper_rejection = last.upperWick > max(last.lowerWick, abs(last.close-last.open)) * 1.4

    recent_high = max(c.high for c in candles[-20:-1])
    recent_low = min(c.low for c in candles[-20:-1])
    near_resistance = (recent_high - closes[-1]) <= avg_range * 0.35
    near_support = (closes[-1] - recent_low) <= avg_range * 0.35
    recent_width = max(c.high for c in candles[-10:]) - min(c.low for c in candles[-10:])
    consolidation = recent_width < avg_range * 5.0

    up_score = 0.0
    down_score = 0.0
    if trend_up: up_score += 2.0
    if trend_down: down_score += 2.0
    if momentum_up: up_score += 1.5
    if momentum_down: down_score += 1.5
    if rsi >= 52 and rsi <= 68: up_score += 1.0
    if rsi <= 48 and rsi >= 32: down_score += 1.0
    if bullish and body_ratio >= 0.45: up_score += 0.8
    if bearish and body_ratio >= 0.45: down_score += 0.8
    if lower_rejection and near_support: up_score += 1.0
    if upper_rejection and near_resistance: down_score += 1.0

    direction = "CALL" if up_score > down_score else "PUT" if down_score > up_score else "NEUTRAL"
    margin = abs(up_score - down_score)
    confidence = min(95, int((margin / 6.3) * 100))
    if consolidation:
        confidence = min(confidence, 45)
    if (direction == "CALL" and rsi >= 75) or (direction == "PUT" and rsi <= 25):
        confidence = min(confidence, 40)

    raw_local = data.localSignal.strip().upper()
    local = "CALL" if raw_local.startswith("CALL") else "PUT" if raw_local.startswith("PUT") else "AGUARDANDO"
    agrees = direction == local and direction in {"CALL", "PUT"}
    enough = confidence >= 55 and margin >= 2.0 and not consolidation
    validated = agrees and enough
    if len(candles) < 40:
        validated = False
        note = "Histórico curto para confirmação externa; mantenha a leitura local como principal."
    elif consolidation:
        note = "Consolidação detectada: sinais direcionais têm maior risco de falso rompimento."
    elif direction == "NEUTRAL":
        note = "Indicadores sem direção convergente; aguarde uma estrutura mais clara."
    elif not agrees:
        note = f"Servidor aponta {direction}, mas diverge do sinal local; confirmação recusada."
    elif not enough:
        note = "Há alguma convergência, mas a força calculada é insuficiente para validar."
    else:
        note = f"Confluência complementar em {direction}: tendência, MACD e estrutura visual alinhados; não garante resultado."
    return {
        "validated": validated,
        "note": note,
        "confidence": confidence,
        "direction": direction,
        "features": {
            "rsi": round(rsi, 2),
            "macdHistogram": round(macd_hist, 6),
            "ema12": round(ema_fast, 6),
            "ema26": round(ema_slow, 6),
            "trend": "UP" if trend_up else "DOWN" if trend_down else "SIDEWAYS",
            "nearSupport": near_support,
            "nearResistance": near_resistance,
            "consolidation": consolidation,
            "bodyRatio": round(body_ratio, 3),
        },
        "source": "server_quant_model",
        "dataQuality": "visual_estimate",
    }



class DiagnosticEvent(BaseModel):
    eventId: str = Field(min_length=8, max_length=64)
    timestamp: int = Field(ge=0)
    stage: str = Field(min_length=1, max_length=40)
    severity: Literal["info", "warning", "error"]
    frameWidth: int | None = Field(default=None, ge=0, le=20000)
    frameHeight: int | None = Field(default=None, ge=0, le=20000)
    frameCount: int | None = Field(default=None, ge=0)
    sampledPixels: int | None = Field(default=None, ge=0)
    candlesFound: int | None = Field(default=None, ge=0, le=1000)
    activeColumns: int | None = Field(default=None, ge=0, le=20000)
    regionWidth: int | None = Field(default=None, ge=0, le=20000)
    regionHeight: int | None = Field(default=None, ge=0, le=20000)
    elapsedMs: int | None = Field(default=None, ge=0)
    signal: str | None = Field(default=None, max_length=32)
    trend: str | None = Field(default=None, max_length=48)
    confirmation: str | None = Field(default=None, max_length=120)
    errorType: str | None = Field(default=None, max_length=80)
    errorCode: str | None = Field(default=None, max_length=80)
    timeframe: str | None = Field(default=None, max_length=24)
    calibrationSuccess: bool | None = None


class DiagnosticBatch(BaseModel):
    schema: Literal["iu-trader-diagnostics-v1"] = "iu-trader-diagnostics-v1"
    appVersion: str = Field(default="unknown", max_length=32)
    events: list[DiagnosticEvent] = Field(min_length=1, max_length=50)


def limit_diagnostics(request: Request) -> None:
    key = request.client.host if request.client else "unknown"
    now = time.monotonic()
    bucket = _diag_requests[key]
    while bucket and now - bucket[0] > WINDOW_SECONDS:
        bucket.popleft()
    if len(bucket) >= _DIAG_MAX_REQUESTS:
        raise HTTPException(status_code=429, detail="Limite temporário de diagnósticos atingido.")
    bucket.append(now)


def store_diagnostics_on_github(batch: DiagnosticBatch) -> str:
    token = os.getenv("GITHUB_DIAGNOSTICS_TOKEN", "").strip()
    if not token:
        raise HTTPException(status_code=503, detail="Armazenamento GitHub ainda não configurado no servidor.")
    repo = os.getenv("GITHUB_DIAGNOSTICS_REPO", "binhozer09/IU-TRADER-AI").strip()
    now = datetime.now(timezone.utc)
    filename = f"diagnostics/inbox/{now:%Y/%m/%d}/{uuid.uuid4().hex}.json"
    document = {
        "schema": batch.schema,
        "receivedAt": now.isoformat(),
        "appVersion": batch.appVersion,
        "events": [event.model_dump(exclude_none=True) for event in batch.events],
    }
    content = base64.b64encode(json.dumps(document, ensure_ascii=False, separators=(",", ":")).encode()).decode()
    body = json.dumps({
        "message": f"Add IU TRADER AI diagnostic batch {now:%Y-%m-%d %H:%M UTC}",
        "content": content,
    }).encode()
    request = UrlRequest(
        f"https://api.github.com/repos/{repo}/contents/{filename}",
        data=body,
        headers={
            "Authorization": f"Bearer {token}",
            "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28",
            "Content-Type": "application/json",
            "User-Agent": "IU-TRADER-AI-Diagnostics",
        },
        method="PUT",
    )
    try:
        with urlopen(request, timeout=8) as response:
            if response.status not in (200, 201):
                raise HTTPException(status_code=502, detail="GitHub não confirmou o armazenamento.")
    except HTTPError as exc:
        raise HTTPException(status_code=502, detail=f"Falha ao gravar diagnóstico no GitHub (HTTP {exc.code}).")
    except (URLError, TimeoutError):
        raise HTTPException(status_code=502, detail="GitHub temporariamente indisponível para receber diagnósticos.")
    return filename


@app.get("/health")
@app.get("/api/index/health")
async def health():
    return {"ok": True, "service": "iu-trader-cloud-assist", "mode": "quantitative_no_external_api",
            "externalApiRequired": False}


@app.post("/v1/diagnostics")
@app.post("/api/index/v1/diagnostics")
async def diagnostics(data: DiagnosticBatch, request: Request):
    limit_diagnostics(request)
    stored_path = store_diagnostics_on_github(data)
    return {"stored": True, "destination": stored_path, "events": len(data.events)}


@app.post("/v1/analyze")
@app.post("/api/index/v1/analyze")
async def analyze(data: AnalyzeRequest, request: Request):
    limit_request(request)
    return analyze_features(data)
