# IU TRADER AI — Cloud Assist

API complementar e stateless para a arquitetura híbrida. O app Android continua fazendo a análise primária local; esta API apenas verifica coerência e devolve uma nota curta.

## Endpoints
- `GET /health`: estado do serviço e informa se a chave do provedor está configurada.
- `POST /v1/analyze`: recebe no máximo 60 candles visuais e os indicadores resumidos; retorna `validated` e `note`.

## Railway
Configure o Root Directory do serviço como `/server` (ou use o Dockerfile `server/Dockerfile` a partir da raiz).
Variáveis:
- `OPENAI_API_KEY`: segredo criado no painel Railway. Nunca colocar no GitHub nem no APK.
- `OPENAI_MODEL`: opcional; padrão `gpt-4.1-mini`.
- `RATE_LIMIT_PER_MINUTE`: opcional; padrão 30 por IP.

O endpoint aceita somente HTTPS no app. Não envia screenshots, credenciais, saldo ou dados pessoais.

## Importante
Os candles vêm de estimativa visual da tela, não de feed OHLC oficial. A resposta online não pode criar nem substituir CALL/PUT e não executa operações. Sem chave do provedor, a API ainda valida formato e coerência local, mas informa que a IA hospedada não foi ativada.
