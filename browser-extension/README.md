# Extensão REVOLKOV VAULT (Firefox, Chrome, Edge, Opera GX)

Desenho completo e regras de segurança: [`docs/EXTENSAO-NAVEGADOR.md`](../docs/EXTENSAO-NAVEGADOR.md).

Estado: **etapa 6 (sugestões nos campos e salvar senha)**. Pareada com o app, a extensão lista as credenciais do site da aba ativa (nome e conta) e preenche usuário e senha quando você clica numa delas. Ligando **Sugerir nos campos de login** na popup, a lista aparece embaixo do campo de login, há **Gerar senha forte** e, depois de um login com senha nova, **Salvar no REVOLKOV VAULT?**. Nunca preenche sozinha e nunca envia o formulário.

## Estrutura

| Caminho | O que é |
|---|---|
| `src/` | Código da extensão, igual para todos os navegadores |
| `manifest.chromium.json` | Manifesto do Chrome, Edge e Opera GX (`service_worker`, `key` que fixa o ID, `externally_connectable` fechado) |
| `manifest.firefox.json` | Manifesto do Firefox (`background.scripts`, ID `revolkov-vault@revolkov.app`) |
| `extension-ids.json` | Única lista de IDs aceitos. O app (`BridgeConfig`) e o registro usam esta lista, e `ExtensionPackageTest` confere se os dois batem |
| `build-extension.ps1` | Monta `build\chromium` e `build\firefox` |
| `build-extension.sh` | O mesmo, no Linux. Lá o registro é feito pelo app instalado (`.deb`) |
| `register-native-host.ps1` | Registra o host nativo para o usuário atual (HKCU). `-Uninstall` desfaz |

## Testar em desenvolvimento

1. `mvn compile` (o relé roda de `target\classes`).
2. `.\browser-extension\build-extension.ps1`
3. `.\browser-extension\register-native-host.ps1`
   - **Rode num PowerShell aberto pelo menu Iniciar, não de dentro do app do Claude nem de outro app da Microsoft Store.** Esses apps são pacotes MSIX, e o Windows desvia o que eles gravam em `HKCU\Software` e `AppData\Local` para uma cópia particular do pacote. O registro parece funcionar lá dentro, mas o Chrome e o Firefox de verdade não o enxergam.
   - Para testar com um cofre de TESTE, use `-VaultDir C:\caminho\do\cofre-teste` e abra o app com `-Dvault.dir` apontando para a mesma pasta.
4. No app: **Configurações › Navegador › Integração com o navegador (beta)**. Pede a senha mestre.
5. Carregue a extensão:
   - **Firefox:** `about:debugging#/runtime/this-firefox` › **Carregar extensão temporária…** › `build\firefox\manifest.json`. Ela some quando o Firefox fecha. A instalação permanente exige assinatura da Mozilla.
   - **Chrome:** `chrome://extensions` › ligue o **Modo do desenvolvedor** › **Carregar sem compactação** › pasta `build\chromium`.
   - **Edge:** `edge://extensions` › **Modo de desenvolvedor** › **Carregar descompactada** › `build\chromium`.
   - **Opera GX:** `opera://extensions` › **Modo de desenvolvedor** › **Carregar sem compactação** › `build\chromium`.
6. Clique no ícone da extensão. Teste os três estados: app fechado, cofre bloqueado (Ctrl+L no app) e cofre aberto.

No Chromium, o ID tem de ser `nkocffcbolcbcnchedccnkgmgogcalij`. Ele vem do campo `key` do manifesto. Se aparecer outro ID, o host nativo recusa a extensão.

Se o popup mostrar "Componente do app não encontrado", o navegador não achou o registro. Confira o passo 3 e reinicie o navegador.
