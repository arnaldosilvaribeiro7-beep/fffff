# LuminaCam — alterações aplicadas

## Interface da câmera
- Removido o botão de Modo PRO da tela principal.
- Removido o painel de controles que dependia desse botão.
- Mantidos os ajustes manuais que já pertencem às configurações da câmera.

## HDR
- Removido o seletor HDR da tela principal e das configurações.
- Removido o modo HDR da configuração de fotografia computacional.
- Removidos os métodos dedicados de captura HDR e o processador de fusão LuckyHDR.
- Renomeado o processador multi-quadro para `MultiFramePhotoProcessor`.
- Removido o campo de intensidade HDR dos perfis XML; tags antigas são ignoradas ao importar.

## Modelos de IA
- Removidos do catálogo os modelos sem artefato móvel com fonte de download configurada: FBCNN, Retinexformer, LuckyHDR e RT-Focuser.
- Mantidos MobileNetV4, MediaPipe Selfie Multiclass e Real-ESRGAN-x4plus, que têm URLs configuradas.
- As etapas que dependiam dos modelos removidos usam apenas os fallbacks clássicos existentes, quando aplicável.

## Super-resolução
- A etapa agora pode atuar em fotos a partir de 1x.
- Em 1x, usa ampliação Lanczos4 de menor custo para evitar a espera do modelo neural.
- A partir de 1,5x, pode usar Real-ESRGAN se o modelo estiver instalado; o download continua sujeito à autorização já configurada no app.
- O limite seguro de saída foi elevado para 4608 px no maior lado.
- O processamento neural informa progresso por blocos, e a etapa de conclusão agora é explicitamente reportada.
- Se a saída neural reduzida for menor que a imagem original, ela é redimensionada para preservar pelo menos as dimensões originais.

## Editor de fotos
- Adicionada uma aba de Cor com temperatura, matiz verde/magenta, saturação global e vibração.
- Implementado o processamento real desses quatro ajustes no motor do editor.
- Adicionado comando Redefinir para restaurar todos os ajustes.
- Aumentada a área dos controles e melhorada a legibilidade dos valores e sliders.

## Verificação
- O ZIP de origem foi extraído e os arquivos alterados foram verificados.
- A verificação sintática do Kotlin não apontou erros de parser (nenhum `expecting`, `redeclaration` ou `conflicting overloads`).
- **Não foi possível executar uma compilação Android completa neste ambiente:** não há Gradle instalado e o projeto recebido não contém `gradle-wrapper.jar`. Portanto, a compilação final ainda precisa ser confirmada no CodeAssist/AndroidIDE.
