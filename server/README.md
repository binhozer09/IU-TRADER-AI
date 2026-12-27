# IU TRADER AI — Cloud Quant Engine

Motor quantitativo complementar sem dependência de API paga ou chave externa.

## Endpoints
- GET /health
- POST /v1/analyze

Recebe 35–60 candles estimados visualmente e calcula EMA 12/26, MACD, RSI, estrutura de candle, suporte/resistência aproximados e consolidação. A validação só é positiva quando a direção calculada converge com o sinal local e há força mínima; nunca cria nem substitui CALL/PUT no app.

## Deploy
Projeto Vercel: root directory `server`. Nenhuma variável de API é necessária. O deploy usa FastAPI/Python.

## Limitações
Os candles são estimativas da imagem da tela, não OHLC oficial. Suporte/resistência são aproximações do histórico enviado. O motor não é modelo treinado por machine learning nem tem aprendizado persistente dos resultados ACERTO/ERRO. Não promete lucro nem executa operações.
