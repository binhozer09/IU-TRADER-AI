# Relatório — IU TRADER AI (sem sinais de entrada)

## Causa raiz do defeito relatado (2–3 candles, 951 colunas coloridas)

Nos prints, a área analisada era **951×1944 (retrato)** com a tela em
**paisagem**. Ou seja: as dimensões da captura estavam fixas/invertidas em
relação à orientação real. Consequências encadeadas:

1. A calibragem automática rodava sobre uma área em retrato que não
   corresponde ao gráfico em paisagem, incluindo UI da plataforma e a
   própria janela flutuante — daí as 951 colunas coloridas (quase toda a
   largura contada como "colorida").
2. Agrupando colunas coloridas contíguas sem separar candles adjacentes
   pelos vales de densidade entre corpos, a fileira inteira fundia em
   2–3 segmentos candidatos.
3. A prévia era desenhada nessa proporção em retrato dentro de uma caixa
   larga: imagem pequena, tela quase toda preta, faixas desproporcionais.

O repositório público continha só o esqueleto inicial (README descrevendo
o escopo, sem a implementação que gerou o APK do print), então a correção
foi construída do zero já sem CALL/PUT, como aceito.

## Correções aplicadas

- Dimensões sempre do display/quadro real na orientação atual
  (`currentWindowMetrics` + `image.width/height`), nunca fixas.
- Rotação durante a captura: `DisplayListener` recria VirtualDisplay e
  ImageReader nas novas dimensões.
- Calibragem automática da região densa de candles, cortando barras/botões
  de UI; janela flutuante excluída pixel a pixel (limites reais na tela).
- Separação de candles adjacentes por vales de densidade entre corpos.
- Prévia completa na proporção real do quadro: a caixa da prévia é
  redimensionada para o aspecto da captura (paisagem = larga), imagem
  inteira visível, sem corte e sem faixa preta desproporcional.
- Validação de dimensões, pixelStride, rowStride e tamanho do buffer,
  com erro registrado em log.
- Sem CALL, PUT, sinal/confirmação de entrada, recomendação, execução
  automática ou promessa de acerto. Sem permissão de INTERNET (offline).

## Testes (resultado real)

10 testes unitários aprovados (JUnit), incluindo gráfico sintético em
paisagem 1280×720 (24/24 candles detectados e separados), dimensões
reais do print **1944×951** (36/36 candles, região em paisagem),
exclusão da janela flutuante, classificação alta/baixa e OHLC,
indicadores, histórico, backtesting descritivo, buffers inválidos,
buffer em paisagem sem inverter dimensões e tela sem candles sem
inventar leitura.

Observação de ambiente: a tarefa `testDebugUnitTest` do Gradle quebrou
neste ambiente ao subir o executor de testes (processo filho sem rede/
memória), então os mesmos testes compilados foram executados direto pelo
JUnit com resultado OK (10 tests). `assembleDebug` rodou pelo Gradle com
BUILD SUCCESSFUL.

## APK

- `~/workspace/your_files/iu-trader-ai/IU-TRADER-AI-debug.apk`
- 870.352 bytes, package `com.iutraderai`, versionCode 1, min SDK 26,
  target/compile SDK 35, assinatura debug v2 verificada (Android Debug),
  zipalign OK, sem permissão de INTERNET.
- SHA-256: 152a9d0ec32d45da08a717104c969866bc3b2d4cfbe148f29c83ff7e148cd7d4

## Não validado

Captura em aparelho real NÃO foi validada aqui (sem acesso ao celular).
Validar no aparelho: instalar, permitir janela flutuante, iniciar captura
com autorização do Android, abrir o gráfico em paisagem, conferir número
de candles, prévia preenchendo a telinha e logs pelo botão
GERAR LOGS → COPIAR LOGS.

## Correção 2026-12-28 (versionCode 2 / 1.1) — janela sumindo + visual original

Bug: janela flutuante bugava/sumia/fechava sozinha ao abrir o app de
gráfico (troca de app + rotação para paisagem). Causas corrigidas:
VirtualDisplay era destruído/recriado na rotação (Android 14+ só permite
um createVirtualDisplay por MediaProjection) — agora resize + troca de
surface, com debounce e filtro do display padrão; janela não era
reposicionada na nova orientação (y de retrato ficava fora da tela em
paisagem) — agora grampeada para dentro da tela; startForeground fora do
try e sem notificação persistente — agora primeiro, tipo mediaProjection,
ongoing; sem vigia — agora vigia reexibe/reposiciona e registra motivo;
projeção encerrada pelo sistema fechava a janela — agora janela fica
visível com aviso; onTaskRemoved/stopWithTask=false, wake lock parcial;
logs da sessão anterior recarregados do arquivo e crash registrado, para
GERAR LOGS mostrar o motivo mesmo após morte do processo.

Visual restaurado igual ao print do usuário: IU TRADER AI, ANALISANDO,
prévia no canto, Tendência / Leitura / Confirmação com ícones, texto da
leitura visual e botão CALIBRAR AUTOMATICAMENTE. Linha do meio é Leitura
descritiva em tempo real (Alta/Baixa/Lateral ou Aguardando leitura), sem
Sinal CALL/PUT. Confirmação = qualidade da leitura (suficiente/provisória/
insuficiente + nº de candles). Campos atualizam a cada quadro analisado.

Testes: 12 JUnit aprovados (10 existentes + 2 de posicionamento da janela
na rotação), executados direto pelo JUnit (executor do Gradle falha neste
ambiente). assembleDebug BUILD SUCCESSFUL. APK 883.412 bytes,
com.iutraderai, versionCode 2, min 26, target 35, assinatura v2 verificada,
zipalign OK, sem INTERNET. SHA-256:
613051403871bdbbadbd6112c9e0263ae8323d45b47e988f2ecc8bf5e2fbfc34

Não validado em aparelho real: comportamento da janela/projeção no Redmi
12 (MIUI) ao abrir a plataforma e girar para paisagem; se ainda sumir,
GERAR LOGS -> COPIAR LOGS traz o motivo registrado.

## Correção 2026-12-28 (versionCode 3 / 1.2) — minimizada útil + leitura não para/zera

Print dele: expandida funcionava (23 candles, Baixa, leitura suficiente,
2460x1080), mas minimizada só mostrava título + ANALISANDO, e após
minimizar/expandir a leitura parava/zerava (0 candles com janela grande).

Correções: minimizada mantém as 3 linhas em tempo real com cor —
Tendência, Leitura e Confirmação (qualidade da leitura + nº de candles,
não confirmação de entrada) — só somem prévia, detalhe e calibrar;
largura fixa ~36% da tela em paisagem minimizada (~42% expandida, antes
o texto esticava para ~67% cobrindo o gráfico), fonte 15sp, arrastável,
botão expandir/fechar. Detector: colunas de UI de altura total removidas
e grupo largo demais subdividido nos vales em vez de rejeitado inteiro.
Quadro com <3 candles mantém a última leitura válida por até 60s (sem
inventar) com aviso; vigia registra nos logs se ficar >6s sem quadro
novo e o motivo provável. Sem CALL/PUT/sinal, offline, sem INTERNET.

Testes: 13 JUnit aprovados (12 + largura minimizada). Gradle não subiu
neste ambiente (daemon morria, memória da VM cheia); APK montado
manualmente com aapt2 + kotlinc embeddable + d8 + zipalign + apksigner,
mesma chave debug do APK anterior (instala por cima). 754.091 bytes,
com.iutraderai, versionCode 3/1.2, min 26, target 35, assinatura v2/v3
verificada, zipalign OK. SHA-256:
26f5ff533af3888bea45c30fee1c4255f15481b1b3b136ee25e83ab5652fcf3e

Não validado em aparelho real: tamanho/leitura da minimizada no Redmi 12
e atualização contínua após minimizar/expandir; se parar, GERAR LOGS ->
COPIAR LOGS traz o motivo registrado.

## Melhoria 2026-12-28 (versionCode 4 / 1.3) — leitura descritiva mais completa

Ele aprovou melhorar a análise. Sinal de hora certa comprar/vender com
precisão garantida foi recusado e NÃO foi adicionado: sem CALL/PUT, sem
sinal/confirmação de entrada, sem recomendação, sem previsão de subir/
descer, sem percentual de acerto prometido.

Melhorias descritivas (candles reais detectados): força da tendência
(fraca/moderada/forte) por inclinação, EMA curta vs longa, proporção de
candles na direção e sequência de topos/fundos — exibida na linha
Tendência nos dois tamanhos de janela. Confluência descritiva contada
(EMA, SMA, RSI, MACD, rompimento, consolidação, posição suporte/
resistência) exibida na linha Confirmação junto à qualidade da leitura
(suficiente/provisória/insuficiente + nº de candles): "N alta / N baixa /
N lateral". Estabilidade com histerese: troca Alta<->Baixa só após 3
quadros consecutivos opostos, leitura dividida (score fraco) vira
Lateral em vez de flipar; logs registram força/score/confluência e
quando a estabilidade segura a troca. Mantidos: janela não some na
rotação, minimizada legível com as 3 linhas, análise não para após
minimizar/expandir, logs GERAR/COPIAR, offline, sem INTERNET.

Testes: 18 JUnit aprovados (13 anteriores + 5 novos: força/confluência
alta forte, baixa forte, série dividida não vira forte, histerese não
flipa, leitura dividida vira lateral), rodados direto pelo JUnit.
Gradle caiu de novo (daemon sem memória); APK montado manualmente com
kotlinc embeddable + d8 + aapt2 + zipalign + apksigner, mesma chave
debug da 1.2 (instala por cima). 668.075 bytes, com.iutraderai,
versionCode 4/1.3, min 26, target 35, assinatura v2/v3 verificada,
zipalign OK, sem INTERNET. SHA-256:
b5438a819f884bb0d2552f9041f90eb8c84764233abef1481011aa334d694cd9

Não validado em aparelho real: força/confluência/estabilidade no
gráfico ao vivo do Redmi 12 dele; só o teste dele confirma.

## Melhoria 2026-12-28 (versionCode 5 / 1.4) — inteligência expert por dentro

Pedido dele esclarecido: análise nível expert, bem mais inteligente por
dentro, SEM adicionar botões, SEM campo visível novo, SEM mudar
layout/janela flutuante e SEM remover nada do código atual. Sem
CALL/PUT, sem sinal/hora de comprar-vender, sem confirmação de
entrada, sem previsão garantida, sem percentual de acerto prometido.

Novo motor interno `analysis/Expert.kt`, somado ao que já existia
(a pontuação da 1.3 continua participando com peso 0.25):
- Regime do gráfico detectado por dentro (tendência forte, tendência,
  lateral, volátil, calmo) por eficiência do deslocamento, força
  direcional tipo ADX, volatilidade média e consolidação.
- Ponderação adaptativa dos fatores existentes (inclinação em várias
  janelas, EMA, SMA, RSI, MACD, rompimento com convicção do corpo,
  consolidação, posição suporte/resistência) conforme o regime: em
  tendência forte mandam inclinação/estrutura/EMA e RSI pesa pouco;
  em lateral mandam suporte/resistência/rompimento e a pontuação
  direcional é encolhida; em volátil, momento/aceleração pesam pouco.
- Estrutura de topos/fundos por pivôs (HH/HL vs LH/LL, recência pesa
  mais) e momento/aceleração entrando no cálculo interno da força e
  da confluência (votos novos somados aos da 1.3, nenhum removido).
- Filtro de ruído: pressão dos candles pondera corpo e recência, e
  candle isolado contrário à sequência pesa só 1/4.
- Limiar de tendência adaptativo por regime/confiança; estabilizador
  adaptativo: lateral/volátil ou confiança baixa exige 5 quadros
  consistentes para trocar Alta<->Baixa, forte e consistente troca
  com 2, um quadro isolado nunca troca sozinho.
- Confiança calibrada da LEITURA (nº de candles, concordância entre
  fatores, regime, volatilidade e estabilidade entre quadros via
  ReadingStability) refletida na linha Confirmação existente
  ("confiança alta/média/baixa" e qualidade rebaixada para provisória
  se a confiança estiver baixa). Nenhum campo novo na tela.
- Logs GERAR/COPIAR incluem regime, fatores, pesos, estrutura,
  momento, aceleração, volatilidade, eficiência, concordância e
  confiança da leitura a cada quadro.

Mantidos: captura paisagem, janela que não some, minimizada com as
3 linhas atualizando, offline, sem INTERNET, package com.iutraderai.

Testes: 28 JUnit aprovados (18 anteriores + 10 novos do motor expert:
regime/pesos em tendência forte e lateral, pesos mudam por regime,
candle isolado não derruba, estrutura alta/baixa, confiança
calibrada, estabilidade entre quadros, estabilizador adaptativo,
confluência com estrutura/momento, log expert), rodados direto pelo
JUnit. APK montado manualmente (kotlinc embeddable + d8 + aapt2 +
zipalign + apksigner), 672.171 bytes, versionCode 5/1.4, min 26,
target 35, assinatura v2/v3 verificada, zipalign OK, resources.arsc
STORED, sem INTERNET. SHA-256:
8ad93aedc3df5da5cf270fbf92f777b91f7b01964a0c92a8519be88a264a65a4
Link direto (sem login, qualquer pessoa com o link baixa), válido
até 2026-12-30T06:24:57+00:00:
https://muse.ai/files/1562435880280650/2210273402905765/hbwhzi4890j8hndiiepuus7f/IU-TRADER-AI-debug.apk

Ressalva de assinatura: a keystore debug das versões anteriores não
foi encontrada nesta VM (só existia uma de outro projeto, com
certificado diferente do APK 1.3 c3bc7a60...). Foi gerada uma nova
em ~/.android/debug.keystore (certificado 6a13ec91...), guardada para
as próximas versões. Consequência: se a 1.3 estiver instalada no
celular, a 1.4 pode NÃO instalar por cima (assinatura diferente);
nesse caso é desinstalar a antiga e instalar a 1.4.

Não validado em aparelho real: comportamento do motor expert no
gráfico ao vivo do Redmi 12 dele (regime/confiança/estabilidade);
só o teste dele confirma. Se algo travar, GERAR LOGS -> COPIAR LOGS
traz regime/fatores/pesos de cada quadro.

## 1.5 — botão calibrar de verdade, calibragem automática e nível acima do expert (2026-12-28)

Causa do botão "não funcionar" (print dele, 21 candles, área 2460x1080):
o listener existia e o arrastar é só no cabeçalho, mas o handler só
pedia rever dimensões/orientação e reposicionar a janela — com o
tamanho igual, nada mudava na tela, sem feedback e sem recalibragem.

Correções:
- Botão responde com feedback imediato: vira "CALIBRANDO…" (com vibração
  leve), linha de status avisa, depois "CALIBRADO ✓" e status com nº de
  candles e tamanho da região recalibrada, segurado 4s para o quadro
  seguinte não apagar. Sem botão/campo novo, layout igual.
- Recalibragem forçada: limpa leitura anterior, estabilizador,
  estabilidade e memória do motor; próximo quadro processa já (sem o
  intervalo de 450ms) detectando a região do zero. Motivo no log
  (categoria "calibragem": manual ou mudança detectada, com região e
  nº de candles).
- Calibragem automática ao trocar de gráfico/timeframe: assinatura leve
  da cena (nº de candles, região, colunas coloridas, grade de cores
  fora da janela) comparada entre quadros; mudança brusca em 2 quadros
  seguidos (candles ±35%, colunas ±45%, região/escala ±25% ou pixels
  ≥38% mudados) dispara recalibragem sozinha, com o mesmo feedback e
  intervalo mínimo de 8s entre automáticas. Quadro normal não recalibra.
- Nível acima do expert, só por dentro: memória entre quadros
  suavizando os fatores (EMA), leitura em duas escalas (janela inteira
  x 12 candles recentes; discordância encolhe score e confiança),
  exaustão/rejeição em suporte/resistência como fator interno
  (pavios longos + corpos encolhendo junto ao extremo) e confiança
  calibrada pelo histórico recente de estabilidade da própria leitura.
  Log traz linha "smarter" com escalas, exaustão e estabilidade.
  Descritivo apenas, sem aviso de comprar/vender.

Testes: 35 JUnit aprovados (28 anteriores + 7 novos: mudança brusca
confirmada, quadro normal não recalibra, cooldown, memória suaviza
fator, duas escalas discordando, exaustão junto à resistência,
confiança pelo histórico estável), rodados direto pelo JUnit (Gradle
caiu por memória da VM). APK montado manualmente (kotlinc embeddable +
d8 + aapt2 + zipalign + apksigner, mesma chave ~/.android/debug.keystore
da 1.4, instala por cima dela), 684.459 bytes, versionCode 6/1.5,
min 26, target 35, assinatura v2/v3 verificada, zipalign OK,
resources.arsc STORED, sem INTERNET. SHA-256:
6d045aaeedba7a98e739c246eefef17102de54f191ec75370bac5453fbe8836a
Link direto (sem login, qualquer pessoa com o link baixa), válido
até 2026-12-30T17:25:02+00:00:
https://muse.ai/files/1562435880280650/2455246411946650/g09gmf209rprasrfl1okva3z/IU-TRADER-AI-debug.apk

Não validado em aparelho real: toque no botão e feedback na janela,
detecção automática ao trocar timeframe (ex.: 8 -> 15) e o nível
smarter no gráfico ao vivo do Redmi 12 dele. Se não recalibrar ao
trocar, GERAR LOGS -> COPIAR LOGS traz a categoria "calibragem".
Nada foi subido para o GitHub.

## 1.6 — candles largos/espaçados, janela cobrindo metade e preço no extremo (2026-12-28)

Print dele (2460x1080, janela expandida cobrindo metade esquerda,
candles grandes visíveis à direita): "0 candles válidos; 911 colunas
coloridas, 6 segmentos rejeitados", Tendência "Em avaliação", Leitura
AGUARDANDO. Diagnóstico reproduzido em simulação: em timeframe curto
(10s/15s) os candles largos e espaçados têm vãos > 24px, a faixa do
gráfico fragmentava na calibragem e a faixa sólida dos botões
CALL/PUT vencia como "maior faixa" — os 6 segmentos rejeitados eram
pedaços de botão/UI, não candles. Sintoma adicional dele: preço bem
embaixo ou queda forte às vezes sem mostrar alta/baixa.

Correções em analysis/CandleDetector.kt (sem botão/campo novo, sem
remover nada, expert/smarter e calibragens manual/automática mantidos):
- Máscara de UI sólida antes da calibragem: platô largo, denso e
  uniforme (botões CALL/PUT) e coluna atravessando quase a altura
  toda (barra de %), com dilatação de 4px. Candle grande sólido de
  queda/subida forte não é mascarado (não atravessa a tela toda nem
  forma platô uniforme largo).
- Faixas candidatas com vão tolerado maior entre candles espaçados,
  pontuadas por colunas com cara de candle; faixas visíveis dos dois
  lados da janela flutuante são fundidas — a exclusão da janela não
  zera mais a leitura quando há candles fora dela. Grupo com centro
  atrás da janela não conta (borda/texto da própria janela).
- Região vertical acompanha a faixa de preço visível (faixa de linhas
  com mais pixels de candle, linhas de UI mascaradas, folga vertical
  sem invadir barra de topo/base): preço bem embaixo ou bem em cima
  continua dentro da região calibrada.
- Separação por segmentos contíguos, corte por vale só em segmento
  largo demais (doji curto entre candles altos não some mais);
  critérios de largura/total/altura aceitam candle largo de timeframe
  curto e doji; sólido só é rejeitado se largo demais para ser candle.
- Se ainda vierem < 3 candles, segunda passada relaxada antes de
  desistir. Poucos candles (1-7) geram leitura provisória com
  confiança baixa (teto 0,44; 1-2 candles = lateral provisória) em
  vez de AGUARDANDO/0, sem inventar candles.

Testes: 39 JUnit aprovados (35 anteriores + 4 novos em
DetectionWideTest: print sintético 2460x1080 com janela cobrindo
metade esquerda/botões/candles largos espaçados = 7 candles e leitura
provisória; queda forte com preço embaixo = 9 candles; subida forte
com preço em cima = 8; poucos candles provisório/confiança baixa).
Detector rodado também no print real dele (2048x899, exclusão
aproximada da janela): 18 candles detectados e leitura gerada, contra
0 da 1.5. APK montado manualmente (kotlinc embeddable + d8 + aapt2 +
zipalign + apksigner, mesma chave ~/.android/debug.keystore da
1.4/1.5, certificado 6a13ec91..., instala por cima), 790.955 bytes,
versionCode 7/1.6, min 26, target 35, assinatura v2/v3 verificada,
zipalign OK, resources.arsc STORED, sem INTERNET. SHA-256:
b2978d0e497b590b301793bf1d4b5b1167b5272390b70739faa43ca3542131d6
APK em ~/workspace/your_files/iu-trader-ai/IU-TRADER-AI-debug.apk.
Link direto: upload aguardando aprovação (cartão expirou sem
resposta; nada foi enviado). Nada foi subido para o GitHub.

Não validado em aparelho real: detecção no gráfico ao vivo do Redmi
12 dele (timeframe curto, janela expandida, preço no extremo). Se
ainda zerar, GERAR LOGS -> COPIAR LOGS traz região, colunas de UI
mascaradas, rejeitados e a passada relaxada para corrigir pelo log.

## 1.7 — em formação separado, toques nos níveis, consistência e extras descritivos (2026-12-28)

Ele testou a 1.6 no Redmi (40 candles, Baixa forte, confiança alta,
batendo com o gráfico caindo do topo) e autorizou as melhorias. Sem
botão/campo novo, sem mudar layout, sem remover nada, sem CALL/PUT,
sem sinal/previsão, offline, sem INTERNET. A barra de porcentagem/
sentimento da plataforma continua ignorada (não é entrada da análise).
Ele rejeitou economia de bateria/quadros por medo de atraso: NÃO foi
colocada. Ao contrário, o intervalo entre quadros analisados caiu de
450ms para ~200ms (tempo real), com intervalo e tempo de processamento
registrados no log (`intervalo=...ms proc=...ms intervaloAlvo=200ms`)
para ele conferir em GERAR LOGS -> COPIAR LOGS.

Melhorias (analysis/Refinements.kt, ligadas no AnalysisEngine,
CaptureService e na linha de detalhe existente da janela):
1. Candle em formação separado: o mais à direita (ainda formando) sai
   da leitura principal, que usa só os fechados; ele aparece como
   informação separada na linha de detalhe/log ("candle em formação de
   alta/baixa (fora da leitura principal)"), sem virar a tendência no
   meio do candle. Com <4 candles não separa (leitura provisória).
2. Toques em suporte/resistência: conta episódios de toque, rejeições
   (fechou longe do nível) e perda de força na região (corpos junto ao
   nível encolhendo), em frase descritiva na linha de detalhe e no log.
3. Histórico de consistência: cada leitura registrada num candle
   fechado novo é conferida 3 candles fechados depois; o log traz
   `consistenciaHistorico avaliadas=N direcaoContinuou=X
   naoContinuou=Y` — registro descritivo do que aconteceu na tela, sem
   percentual prometido e sem promessa de acerto. Quadro repetido do
   mesmo candle não conta duas vezes (sequência de fechamentos).
4. Extras descritivos pedidos depois: rejeição por pavio longo contra o
   movimento; força do corpo (corpo médio vs pavio, corpos crescendo/
   diminuindo); divergência descritiva preço x RSI (topo maior com RSI
   menor, e o inverso no fundo); posição do preço na faixa recente (%)
   e distância até suporte/resistência em movimentos médios; sequência
   atual de candles na mesma direção, com aviso descritivo de sequência
   longa (>=5). Vão para detalhe/log e ajustam só a confiança da
   leitura (fator 0,85–1,05).
5. Internas: recalibragem automática também ao detectar zoom/mudança
   de escala (largura e espaçamento medianos dos candles mudando >=30%
   juntos, confirmada em 2 quadros, com cooldown); candle duplicado/
   fantasma no mesmo x com OHLC parecido descartado; força suavizada
   entre quadros sem atrasar troca real (salto/inversão forte reflete
   na hora); log mais completo com todas as métricas novas.

Testes: 52 JUnit aprovados (39 anteriores + 13 novos em
Improvements17Test: em formação não vira tendência, poucos candles não
separa, toques/rejeição/perda de força na resistência, consistência
nos candles seguintes sem duplicar quadro, detecção de candle fechado
sem contar repetido, duplicado descartado, zoom recalibra e escala
igual não, força suavizada sem atrasar troca real, rejeição por pavio,
corpos crescendo/diminuindo, divergência preço x RSI, posição na
faixa/distâncias e sequência longa), rodados direto pelo JUnit.
APK montado manualmente (kotlinc embeddable + d8 + aapt2 + zipalign +
apksigner, mesma chave ~/.android/debug.keystore da 1.4–1.6,
certificado 6a13ec91..., instala por cima da 1.6), 692.651 bytes,
versionCode 8/1.7, min 26, target 35, assinatura v2/v3 verificada,
zipalign OK, resources.arsc STORED, sem INTERNET. SHA-256:
bc6700b52bd0120edd5051042c267baad0d19895681a95dcb3b567c3c1d226c8
APK em ~/workspace/your_files/iu-trader-ai/IU-TRADER-AI-debug.apk.
Nada foi subido para o GitHub.

Não validado em aparelho real: comportamento das melhorias e do
intervalo de 200ms no gráfico ao vivo do Redmi 12 dele (se o
processamento por quadro passar de 200ms, o log mostra em proc=...ms e
o quadro seguinte entra logo depois, sem acumular atraso). Se algo
estranhar, GERAR LOGS -> COPIAR LOGS traz em formação, toques,
consistência, extras, intervalo e processamento de cada quadro.
