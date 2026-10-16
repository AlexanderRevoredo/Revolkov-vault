# Publicar a extensão nas lojas

Roteiro para quando for distribuir a extensão REVOLKOV VAULT. A conta e o envio em cada loja são feitos por você: exigem cadastro, aceite de termos e, no Chrome, pagamento.

## 1. Gerar os pacotes

```
.\browser-extension\build-extension.ps1 -Store
```

Saem em `browser-extension\build\store\`:
- `revolkov-vault-chromium-<versão>.zip`: Chrome Web Store, Edge Add-ons e Opera Addons. Vai **sem** o campo `key`, porque as lojas dão o próprio ID e recusam manifesto com `key`.
- `revolkov-vault-firefox-<versão>.zip`: addons.mozilla.org (AMO).

A cada envio, suba `version` nos dois `manifest.*.json`. A loja recusa versão repetida, e o Chrome só recarrega uma extensão local quando a versão muda.

## 2. Lojas

| Loja | Conta | Observações |
|---|---|---|
| Chrome Web Store | Conta de desenvolvedor Google, taxa única de US$ 5 | Revisão costuma levar dias; `nativeMessaging` pede justificativa. O Opera e o Opera GX também instalam extensões da Chrome Web Store. |
| Microsoft Edge Add-ons | Partner Center, gratuito | Pode reaproveitar o mesmo zip. |
| Opera Addons | Conta Opera, gratuito | Opcional: o Opera instala da Chrome Web Store. |
| Firefox (AMO) | Conta Mozilla, gratuito | Listada (aparece na loja) ou **não listada** (só assinada, para distribuir você mesmo). Sem assinatura, o Firefox normal só aceita a extensão como temporária. |

## 3. Depois do primeiro envio: os IDs

Cada loja Chromium dá um ID diferente. O app só aceita extensões cujos IDs conhece. Então, antes de lançar a versão do app que conversa com a extensão publicada:
1. Acrescente cada ID em `browser-extension/extension-ids.json` (lista `chromium`). O ID do Firefox continua `revolkov-vault@revolkov.app`.
2. Acrescente os mesmos IDs em `BridgeConfig.CHROMIUM_EXTENSION_IDS`. O `ExtensionPackageTest` falha se os dois não baterem.
3. Gere uma versão nova do app. Ao abrir com a integração ligada, o app regrava os manifestos do host com a lista nova.

Mantenha o ID de desenvolvimento (`nkocffcbolcbcnchedccnkgmgogcalij`) na lista enquanto usar a extensão carregada sem compactação. Se quiser, a Chrome Web Store mostra a chave pública do item (Pacote › Ver chave pública): com ela no campo `key` do `manifest.chromium.json`, a versão de desenvolvimento passa a ter o mesmo ID da loja.

## 4. Textos para a ficha

**Nome:** REVOLKOV VAULT

**Resumo curto** (até 132 caracteres):
> Preenche suas senhas a partir do cofre REVOLKOV VAULT instalado neste computador. Nada passa pela internet.

**Descrição:**
> A extensão oficial do REVOLKOV VAULT, o cofre de senhas que fica só no seu computador.
>
> - Lista as credenciais do site aberto e preenche usuário e senha com um clique, com o atalho Alt+Shift+L ou pelo botão direito no campo.
> - Conversa só com o app REVOLKOV VAULT instalado nesta máquina (Native Messaging). Nenhuma senha passa pela internet nem fica guardada na extensão.
> - Pareamento com código de 6 dígitos aprovado no app, e conversa cifrada de ponta a ponta entre a extensão e o app.
> - Só oferece uma credencial no site certo (mesmo domínio ou subdomínio, nunca endereço parecido) e nunca envia formulários sozinha.
>
> Requer o app REVOLKOV VAULT 1.10.0 ou mais novo, com Configurações › Navegador › Integração com o navegador ligada.

**Justificativa das permissões** (a Chrome Web Store pede uma por permissão):
- `nativeMessaging`: falar com o app REVOLKOV VAULT instalado no computador, onde fica o cofre. É o único canal da extensão; não há servidor.
- `activeTab`: ler o endereço da aba e preencher o login nela, só quando a pessoa clica no ícone, usa o atalho ou o menu.
- `scripting`: escrever usuário e senha nos campos de login da aba ativa, a pedido da pessoa.
- `contextMenus`: o item "Preencher com REVOLKOV VAULT" no menu do botão direito sobre campos de texto.

**Uso de dados** (formulários de privacidade das lojas; no Firefox, `data_collection_permissions` já declara "none"):
- A extensão não coleta, não envia e não vende dados. Não há servidor nem análise de uso.
- O endereço da aba ativa vai só para o app local, para encontrar as credenciais do site, e só quando a pessoa aciona a extensão.
- Usuário e senha vêm do app local e vão direto para os campos da página; a extensão não os guarda.
- A extensão guarda só a chave de pareamento com o app, como chave não extraível do WebCrypto, no armazenamento da própria extensão.

**Política de privacidade:** as lojas pedem um link público. O texto acima serve de base. Publique-o num endereço do produto (por exemplo, a página do REVOLKOV VAULT) antes do envio.

**Capturas de tela:** a popup com a lista de credenciais (cofre de teste, nunca o real), a popup pedindo o pareamento e o app com o código. Tamanho na Chrome Web Store: 1280×800 ou 640×400.
