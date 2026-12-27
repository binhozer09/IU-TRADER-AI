# IU TRADER AI

Aplicativo Android de uso pessoal para análise visual e assistida de gráficos da IQ Option.

## Escopo confirmado

- Aplicativo Android independente.
- Janela flutuante (sobreposição) que pode ser movida e minimizada.
- Captura da tela iniciada com autorização explícita do Android.
- Análise visual do gráfico e apresentação de contexto: tendência, estado do mercado e possíveis cenários de CALL/PUT.
- Estado **AGUARDANDO** quando os critérios não forem suficientes.
- Histórico dos sinais e resultados observados.
- Controles claros para iniciar, pausar e encerrar a análise.
- **Sem clique automático** e sem envio de ordens. A decisão e qualquer operação permanecem manuais.

## Princípios de segurança e honestidade

- Não solicitar permissões antes de explicar sua finalidade.
- Usar os fluxos oficiais do Android para captura de tela e sobreposição.
- Exibir que a captura está ativa e permitir interrompê-la.
- Não apresentar uma nota de confiança como probabilidade comprovada de acerto.
- Não prometer lucro ou taxa de acerto. Validar sinais primeiro em demonstração e registrar também os erros.
- A captura de tela pode ser limitada por telas protegidas, versão do Android ou comportamento da IQ Option.

## Etapas de desenvolvimento

1. Estrutura Android nativa em Kotlin.
2. Tela inicial e configuração guiada de permissões.
3. Serviço de sobreposição flutuante, arrastável e minimizável.
4. Captura de tela via MediaProjection, com consentimento do usuário.
5. Leitura visual do gráfico e detecção de elementos.
6. Regras de análise, sinais explicáveis e estado AGUARDANDO.
7. Histórico, testes e calibração em conta de demonstração.

## Estado atual

Repositório inicializado para começar a implementação. A análise visual ainda precisa ser desenvolvida e validada; este README não representa um aplicativo funcional pronto.
