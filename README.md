# IU TRADER AI

Aplicativo Android (Kotlin, package `com.iutraderai`, compile SDK 35, min SDK 26,
Java 17) de análise visual de gráficos a partir da captura real da tela.

## O que faz

- Captura real com MediaProjection e autorização oficial do Android.
- Funciona em retrato e paisagem; ao girar a tela, VirtualDisplay e
  ImageReader são recriados nas novas dimensões, sem inverter largura/altura.
- Calibragem automática da região do gráfico (sem sliders manuais).
- A janela flutuante é excluída pixel a pixel da região analisada.
- Detecção e separação de candles adjacentes por vales de densidade,
  classificação alta/baixa e OHLC estimado em unidades normalizadas da
  região (nunca cotações inventadas).
- Tendência alta/baixa/lateral, EMA, SMA, RSI, MACD, suporte, resistência,
  Fibonacci, rompimento, consolidação, confluência descritiva, histórico
  de análises e backtesting descritivo.
- Janela flutuante arrastável, minimizável e fechável, sem bloquear os
  controles da plataforma; prévia da captura completa, na proporção real
  do quadro, sem corte e sem faixas pretas desproporcionais.
- Botão único GERAR LOGS → COPIAR LOGS na tela principal; logs locais
  completos, nada sai do aparelho.
- Totalmente offline: o manifesto não pede permissão de INTERNET.

## O que não faz

Não mostra CALL, PUT, sinal ou confirmação de entrada, não recomenda
compra/venda, não executa operações e não promete taxa de acerto. Com
dados insuficientes mostra AGUARDANDO / LEITURA INSUFICIENTE.

## Build

Abra no Android Studio ou rode `./gradlew :app:testDebugUnitTest :app:assembleDebug`
(JDK 17, Android SDK 35).

## Validação

Testes unitários cobrem detecção/separação de candles em gráfico sintético
em paisagem, exclusão da janela flutuante, classificação, indicadores,
histórico, backtesting, buffers inválidos e ausência de candles.
A captura em aparelho real precisa ser validada no celular do usuário:
autorizar janela flutuante e captura, abrir o gráfico em paisagem e
conferir candles detectados e prévia na janela.
