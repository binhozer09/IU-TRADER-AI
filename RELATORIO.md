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
