import json
import os
import time
from collections import defaultdict, deque
from typing import Literal

import httpx
from fastapi import FastAPI, HTTPException, Request
from pydantic import BaseModel, Field, field_validator

app = FastAPI(title="IU TRADER AI — Cloud Assist", version="1.0.0")

WINDOW_SECONDS = 60
MAX_REQUESTS_PER_WINDOW = int(os.getenv("RATE_LIMIT_PER_MINUTE", "30"))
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
        if not (-1e12 < value < 1e12):
            raise ValueError("non-finite or out-of-range candle value")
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


def local_checks(data: AnalyzeRequest) -> tuple[bool, str]:
    candles = data.candles
    for candle in candles:
        if candle.high < max(candle.open, candle.close) or candle.low > min(candle.open, candle.close):
            return False, "A série recebida contém candles inconsistentes; confira a calibração visual."
        if candle.high <= candle.low:
            return False, "A amplitude dos candles é inválida; a leitura visual precisa ser recalibrada."
    ranges = [c.high - c.low for c in candles]
    avg_range = sum(ranges[-14:]) / min(14, len(ranges))
    recent_move = abs(candles[-1].close - candles[-6].open)
    if avg_range <= 0:
        return False, "Não foi possível estimar volatilidade suficiente."
    if recent_move < avg_range * 0.35:
        return False, "Mercado aparentemente comprimido: a confirmação externa é fraca."
    return True, "Estrutura visual recebida e coerente; confirmação externa ainda é complementar."


async def ask_model(data: AnalyzeRequest) -> tuple[bool, str]:
    api_key = os.getenv("OPENAI_API_KEY", "").strip()
    if not api_key:
        ok, note = local_checks(data)
        return False, "Servidor conectado, mas OPENAI_API_KEY ainda não foi configurada. " + note

    compact = {
        "timeframe": data.timeframe,
        "localSignal": data.localSignal,
        "localTrend": data.localTrend,
        "localConfirmation": data.localConfirmation,
        "rsi": data.rsi,
        "candles": [c.model_dump() for c in data.candles[-40:]],
    }
    system = (
        "Você é um verificador técnico secundário do IU TRADER AI. "
        "Os candles são estimativas extraídas visualmente de uma captura, não OHLC oficial. "
        "Não dê recomendação financeira, não prometa lucro e não crie CALL/PUT. "
        "Não substitua o sinal local. Responda somente JSON com "
        "{validated:boolean,note:string}. validated só pode ser true se houver "
        "convergência clara e dados suficientes; caso contrário false. "
        "A nota deve ser curta, em português brasileiro, e mencionar incerteza."
    )
    async with httpx.AsyncClient(timeout=httpx.Timeout(5.0, connect=2.5)) as client:
        response = await client.post(
            "https://api.openai.com/v1/chat/completions",
            headers={"Authorization": f"Bearer {api_key}"},
            json={
                "model": os.getenv("OPENAI_MODEL", "gpt-4.1-mini"),
                "temperature": 0.1,
                "response_format": {"type": "json_object"},
                "messages": [
                    {"role": "system", "content": system},
                    {"role": "user", "content": json.dumps(compact, ensure_ascii=False)},
                ],
            },
        )
        response.raise_for_status()
        content = response.json()["choices"][0]["message"]["content"]
        parsed = json.loads(content)
        note = str(parsed.get("note", "Sem confirmação adicional."))[:240]
        # Nunca valida um sinal de espera/insuficiente.
        validated = bool(parsed.get("validated", False)) and data.localSignal.upper() not in {
            "AGUARDANDO", "WAIT", "INSUFFICIENT"
        }
        return validated, note


@app.get("/health")
async def health():
    return {
        "ok": True,
        "service": "iu-trader-cloud-assist",
        "modelConfigured": bool(os.getenv("OPENAI_API_KEY")),
    }


@app.post("/v1/analyze")
async def analyze(data: AnalyzeRequest, request: Request):
    limit_request(request)
    try:
        validated, note = await ask_model(data)
        return {"validated": validated, "note": note, "source": "secondary_cloud_check"}
    except httpx.TimeoutException:
        raise HTTPException(status_code=504, detail="A IA online excedeu o tempo limite.")
    except httpx.HTTPStatusError as exc:
        # Não expor corpo da resposta do provedor nem segredos.
        raise HTTPException(status_code=502, detail=f"Provedor de IA respondeu HTTP {exc.response.status_code}.")
    except (KeyError, ValueError, json.JSONDecodeError):
        raise HTTPException(status_code=502, detail="Resposta inválida do provedor de IA.")
