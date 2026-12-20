# Extensão de navegador: desenho

Situação: outubro de 2026. Navegadores da primeira leva: **Firefox, Chrome, Edge e Opera GX**.

## 1. Objetivo da v1

Preencher usuário e senha de um site a partir do cofre do app, **sempre a pedido da pessoa**, sem que nenhuma senha passe pela internet e sem que outra extensão ou outro programa consiga tirar algo do cofre.

Fica de fora da v1: salvar senhas novas vindas do navegador, preencher sozinho ao carregar a página, cartões e endereços, 2FA, Safari, celular.

## 2. Arquitetura

```
 página do site                      (nunca fala com o app)
      ▲  preenche os campos
      │
 script de conteúdo da extensão      (só escreve nos campos; não pede nada)
      ▲
      │  mensagem interna da extensão
 background da extensão ── popup     (a pessoa clica no ícone e escolhe)
      │
      │  Native Messaging (stdin/stdout de um processo local)
      ▼
 revolkov-bridge (relé)              iniciado PELO NAVEGADOR; não abre o cofre,
      │                              não guarda nada, só repassa bytes
      │  TCP só em 127.0.0.1 (porta livre), com o segredo de
      │  ~/password-manager/bridge.json (arquivo legível só pelo dono)
      ▼
 app REVOLKOV VAULT (aberto)         é o único que tem a chave do cofre
```

- O **app** é quem tem o cofre aberto. Com ele fechado ou bloqueado, a extensão não consegue nada; só mostra o estado.
- O **relé** existe porque o navegador só conversa com um programa que ele mesmo inicia. Ele é burro de propósito: não abre o cofre, não guarda chave e, a partir da etapa 3, só vê dados cifrados.
- Um código-fonte de extensão para todos. Muda só o `manifest.json`: o Chromium (Chrome, Edge, Opera GX) usa `service_worker` e `key`; o Firefox usa `background.scripts` e `browser_specific_settings.gecko.id`. O script `build-extension.ps1` monta as duas pastas.

## 3. Quem pode falar com o cofre (o ponto mais importante)

Cada camada impede um tipo de ataque. Nenhuma sozinha basta.

| Ameaça | Defesa |
|---|---|
| **Outra extensão** chama o nosso relé | O manifesto do host nativo lista só os IDs das NOSSAS extensões (`allowed_origins` no Chromium, `allowed_extensions` no Firefox). O próprio navegador recusa a conexão de qualquer outra. |
| Outra extensão manda mensagem para a NOSSA extensão | O manifesto Chromium tem `externally_connectable: { "ids": [] }` (ninguém de fora). O background não registra `onMessageExternal`, e as mensagens internas são aceitas só da própria popup da extensão (`sender.id` igual ao nosso, sem `sender.tab`). |
| Página do site pede senha pelo nosso script de conteúdo | O script de conteúdo não pede nada: só recebe "preencha estes campos" do background. O site certo é decidido pelo background a partir da URL da aba (API do navegador), nunca pelo que a página ou o script dizem. Nenhum recurso da extensão é `web_accessible_resources`. |
| Site falso parecido (phishing) | A credencial só é oferecida quando o domínio da aba bate com o campo **Site** dela (regras na seção 6). Em domínio diferente, nada aparece, mesmo que a página seja idêntica. |
| Outro **programa** do computador conecta direto na porta do app | A porta só escuta em 127.0.0.1 (nada de fora do computador). Quem conecta precisa apresentar o segredo de `bridge.json`, que é sorteado de novo (32 bytes) a cada vez que a integração liga e fica num arquivo criado já com permissão só do usuário dono. Outro usuário do Windows não o lê. A comparação é em tempo constante. Para programas do MESMO usuário: **pareamento** (etapa 3). Sem a chave de pareamento, o app não responde nada além de "não pareado". |
| Programa que se finge de app (escreve um `bridge.json` falso) para ver o que a extensão pede | No pareamento, os dois lados mostram um código de verificação derivado da troca de chaves. Se não bater, a pessoa recusa. Depois, toda resposta do app prova que ele conhece a chave de pareamento. |
| Relé ou outro processo lendo o tráfego | A partir da etapa 3, pedidos e respostas são cifrados ponta a ponta (extensão ↔ app). O relé só repassa bytes cifrados. |
| Reenvio de uma mensagem antiga gravada | Cada sessão tem chave nova (nonces dos dois lados) e contador por mensagem. Mensagem repetida ou fora de ordem derruba a sessão. |
| Extensão desconhecida carregada "sem empacotar" com o mesmo ID | Exige o modo desenvolvedor e acesso ao computador. Mesmo assim, ela não tem a chave de pareamento. Na loja, o ID é atribuído pela loja. |

Limite honesto: um programa malicioso rodando com o MESMO usuário do Windows enquanto o cofre está aberto pode, no pior caso, ler a memória do navegador ou do app, ou capturar o teclado. Nenhum gerenciador de senhas protege contra isso, e a documentação diz isso claramente.

Também por segurança:
- A integração com o navegador vem **desligada**. Liga em Configurações, com a senha mestre. Desligada, o app nem abre a porta, e `bridge.json` não existe.
- O app mostra quais extensões estão pareadas e permite revogar cada uma. Trocar a senha mestre, restaurar backup ou "Apagar tudo" revoga todas.
- O relé nunca grava arquivo nem log com conteúdo; só escreve erros técnicos no stderr (o navegador guarda no log dele).
- Mensagens têm limite de tamanho (64 KiB) nos dois sentidos. Acima disso, a conexão cai.

## 4. Protocolo

**Transporte.** Navegador ↔ relé e relé ↔ app usam o mesmo enquadramento do Native Messaging: 4 bytes de tamanho (little-endian) seguidos de JSON em UTF-8.

**Relé → app, primeira mensagem de toda conexão:**

```json
{"v":1,"type":"relay-hello","browser":"chromium","caller":"<id da extensão>","token":"<segredo de bridge.json>"}
```

- `caller` vem dos argumentos que o navegador passa ao relé: no Chromium, a origem `chrome-extension://<id>/`; no Firefox, o ID da extensão.
- O app confere o segredo e se o ID está na lista. Se aceitar, responde `relay-welcome`; se não, `refused` e fecha.
- O ID é uma checagem a mais, porque um programa local pode mentir nele. Quem protege de verdade é o pareamento.

**Por que TCP local e não socket Unix (AF_UNIX).** O Java 21 aceita AF_UNIX no Windows, e foi a primeira escolha, mas o teste mostrou três problemas no Windows: o arquivo do socket não aceita permissão própria, não pode ser apagado pelas APIs comuns e, sobrando de uma queda, impede o app de escutar de novo. Porta em loopback mais um segredo num arquivo protegido dá a mesma garantia, sem esses problemas.

**Extensão → app (etapa 2, protótipo):**

| Pedido | Resposta |
|---|---|
| `{"v":1,"id":7,"type":"status"}` | `{"v":1,"id":7,"type":"status","state":"unlocked"\|"locked","app":"1.9.2"}` |

O relé responde por conta própria `{"type":"status","state":"app-closed"}` quando o app não está aberto, ou está com a integração desligada.

**Etapa 3: pareamento** (implementado; contas em `BridgeCrypto.java` e `browser-extension/src/crypto.js`, conferidas entre si por `BridgeCryptoTest` com valores calculados no Edge e no Firefox):

| Passo | Extensão → app | App → extensão |
|---|---|---|
| 1 | `pair-start`: **compromisso** = SHA-256(chave pública + nonce da extensão) e um nome ("Firefox · Windows") | `pair-offer`: chave pública e nonce do app |
| 2 | `pair-reveal`: a chave pública e o nonce prometidos | (espera a pessoa) `pair-done` com `pairingId` e uma prova HMAC; ou `pair-error` |

- O compromisso obriga a extensão a escolher a chave antes de ver a do app. Assim, nenhum dos lados (nem um programa no meio) consegue testar chaves até os dois códigos coincidirem.
- Os dois calculam a mesma chave de pareamento (ECDH P-256 + HKDF-SHA256) e o mesmo **código de 6 dígitos**. A extensão mostra o código; o app abre a janela "Uma extensão quer se conectar a este cofre", com o código grande. **A aprovação só existe no app.** O botão padrão é Recusar, então Enter não aprova.
- O app espera até 2 minutos. Sem resposta, a janela fecha sozinha. Depois de uma recusa ou de um tempo esgotado, novos pedidos esperam 10 segundos (contra enxurrada de janelas). Só um pareamento por vez, no máximo 10 extensões pareadas.
- A extensão confere a prova final do app: se alguém estivesse no meio, as chaves seriam diferentes e a prova não bateria.
- **Onde fica a chave:**
  - no app, dentro do cofre cifrado (linha `\@bridge|…`), junto com o navegador e o ID da extensão que parearam;
  - na extensão, no IndexedDB dela, importada como chave **não extraível** do WebCrypto (nem o código da extensão lê os bytes de volta).
- **O pareamento só vale para o mesmo navegador e a mesma extensão.** Um `pairingId` copiado para outra extensão recebe `unknown-pairing`.
- **Revogação:** em Configurações › Navegador, cada extensão pareada tem "Remover". Trocar a senha mestre, restaurar um backup ou recuperar pela frase remove todas. Remover ou bloquear o cofre derruba as conexões abertas.

**Toda sessão (uma por conexão):** `session-start` (pairingId + nonce da extensão) → `session-accept` (nonce do app + prova HMAC de que o app conhece a chave) → chaves de sessão novas para cada sentido (HKDF). Daí em diante tudo vai em `sealed`: AES-256-GCM com número de sequência no IV e no AAD. Mensagem repetida, pulada, fora de ordem ou adulterada derruba a conexão. Com o cofre bloqueado a sessão nem abre (`locked`). Nesta etapa, dentro da sessão só existe `status`.

**Etapa 4: busca e preenchimento** (implementado). Os dois pedidos só existem DENTRO da sessão cifrada; em texto puro o app responde `unknown-type`.
- `find {url}`: a extensão manda a URL da aba ativa. O app devolve o host e, para cada credencial que vale para aquele site (seção 6), só `id`, nome e conta, nunca a senha (no máximo 50).
- `fill {id, url}`: o app confere DE NOVO se a credencial existe e vale para a URL, e só então devolve conta e senha, uma vez. A barra de status do app mostra "Usuário e senha de X enviados ao navegador (host)".
- Com o cofre bloqueado, os dois respondem `locked`. Notas seguras e credenciais sem senha nunca aparecem.

Na extensão:
- **Permissões:** `activeTab` e `scripting`, sem `host_permissions` nem scripts fixos nas páginas. Assim a extensão só enxerga a URL da aba e só consegue escrever nela depois que a pessoa clica no ícone, e só naquela aba.
- **Na popup:** aparecem nome e conta. A senha nunca aparece na popup.
- **Ao clicar numa credencial:** o background confere se a aba e a URL são as mesmas da busca, pede a senha ao app e injeta uma função só no quadro principal. Essa função confere a origem da página de novo (a página pode ter navegado no meio), preenche usuário e senha pelo "setter" nativo com os eventos `input`/`change` (para frameworks como o React perceberem) e **nunca envia o formulário**.
- **Campos ignorados:** os escondidos, desabilitados e somente leitura (iscas comuns em páginas de phishing). O usuário é o campo de texto/e-mail mais próximo antes da senha.

**Atalho e menu do botão direito** (sem abrir a popup):
- O atalho **Alt+Shift+L** (dá para trocar em `chrome://extensions/shortcuts` ou em Firefox › Extensões › ⚙ › Gerenciar atalhos) e o item "Preencher com REVOLKOV VAULT" no menu do botão direito sobre um campo editável.
- Os dois contam como pedido da pessoa, como o clique no ícone: liberam a aba atual (`activeTab`) só por causa desse gesto. A única permissão nova é `contextMenus`.
- Com **uma** credencial para o site, preenchem direto e mostram um ✓ no ícone.
- Com várias, nenhuma ou algum problema, abrem a popup no Chrome/Edge/Opera. No Firefox, a popup só pode abrir no instante exato do gesto, antes da resposta do app; por isso o ícone mostra o número de credenciais (ou "!") e a explicação no título.
- O Ctrl+Shift+L foi descartado porque o Edge não o libera.

## 5. Registro do host nativo no Windows (por usuário, sem administrador)

| Navegador | Chave em `HKCU\Software\…` | Manifesto |
|---|---|---|
| Chrome | `Google\Chrome\NativeMessagingHosts\com.revolkov.vault` | `allowed_origins` |
| Edge | `Microsoft\Edge\NativeMessagingHosts\com.revolkov.vault` | `allowed_origins` |
| Opera / Opera GX | usam a chave do **Chrome** (acima) | `allowed_origins` |
| Firefox | `Mozilla\NativeMessagingHosts\com.revolkov.vault` | `allowed_extensions` |

Conferido no Opera GX 136: ele só lê as chaves `Google\Chrome` e `Chromium`, e as chaves `Opera Software\…\NativeMessagingHosts` nunca são usadas. O mesmo ID de extensão funciona nele, carregando `build\chromium` como no Chrome.

- Desenvolvimento: `browser-extension\register-native-host.ps1` cria os manifestos e um `.bat` que roda o relé com o Java instalado. `-Uninstall` desfaz.
- **App instalado** (etapa 5): o instalador traz um segundo executável de console, `revolkov-bridge.exe`, ao lado do `REVOLKOV VAULT.exe`. O próprio **app** grava os manifestos em `%LOCALAPPDATA%\REVOLKOV VAULT
ative-host` e as chaves do Chrome, do Edge e do Firefox quando a integração está ligada, e regrava a cada abertura (acompanha atualização e mudança de pasta). Ao desligar a integração, o app remove o registro. Configurações › Navegador mostra o estado do registro. Ao desinstalar o app sem desligar a integração antes, as chaves ficam apontando para um `.exe` que não existe; os navegadores só dizem "componente não encontrado".

### No Linux

O app instalado pelo `.deb` grava `com.revolkov.vault.json` (ver `LinuxHostRegistration`) em `~/.mozilla/native-messaging-hosts/` e, para cada navegador que já tem pasta em `~/.config`, em `google-chrome`, `chromium`, `microsoft-edge` e `BraveSoftware/Brave-Browser` (subpasta `NativeMessagingHosts`). O relé é `/opt/revolkov-vault/bin/revolkov-bridge`. Desligar a integração apaga os manifestos. A extensão é montada com `browser-extension/build-extension.sh`.

## 6. Correspondência de site (etapa 4)

Implementado em `SiteMatcher.java`, com `SiteMatcherTest`:
- Compara só o host do campo **Site** da credencial. Credencial sem Site nunca aparece; o nome do serviço não conta.
- Página em HTTPS: vale credencial https ou http. Página em HTTP: só credencial HTTP com host idêntico.
- Mesmo host: oferece. Subdomínio do host salvo (salvo `google.com`, aba `accounts.google.com`): oferece, **desde que** o salvo não seja um sufixo público. A Public Suffix List da Mozilla vai embutida (`src/main/resources/psl/public_suffix_list.dat`, MPL 2.0, baixada de publicsuffix.org em 16/10/2026). Sem ela, `github.io` liberaria todos os sites do GitHub Pages.
- Nunca o inverso (salvo `accounts.google.com` não vale para `google.com`), nunca por "parecido" (`github.com.evil.io`, letras de outro alfabeto em punycode), nunca por título da página.
- Porta: a da credencial, ou a padrão. IP, `localhost` e nomes sem ponto: só idênticos. Domínios com acento são comparados na forma ASCII (punycode).
- Preenche só o quadro principal da aba. Iframes da mesma origem ficam para depois.
- A lista de sufixos muda com o tempo: atualizar o arquivo a cada versão do app.

## 7. Lojas e IDs

- Chrome Web Store, Edge Add-ons e Opera Addons dão cada um um ID diferente. Os três entram em `allowed_origins`. No desenvolvimento, o campo `key` do manifesto fixa o ID da versão sem empacotar.
- Firefox: o ID vem do próprio manifesto (`revolkov-vault@revolkov.app`). Para instalar de forma permanente, a extensão precisa ser assinada pela Mozilla (AMO, listada ou não listada). Para testar, `about:debugging` → "Carregar extensão temporária".
- Os IDs aceitos ficam num lugar só (`browser-extension/extension-ids.json`). Um teste garante que o app, o script de registro e o manifesto concordam entre si.

## 8. Etapas

1. Este documento. ✔
2. Protótipo do canal: relé, porta local no app, extensão com popup "app fechado / cofre bloqueado / cofre aberto", nos quatro navegadores. ✔ Testado com o relé real (processo, stdin/stdout, cerca de 0,1 s com a subida da JVM). Falta o teste ao vivo em cada navegador.
3. Pareamento e canal cifrado. ✔ Testes no Java (protocolo completo, ataques de repetição, adulteração e troca de extensão), contas iguais conferidas no Edge e no Firefox, e pareamento de ponta a ponta com a extensão real no Edge. Testado ao vivo pelo usuário (Chrome e Firefox, 16/10/2026): pareamento, recusa, remoção no app, bloqueio e app fechado.
4. Busca por site e preenchimento. ✔ Testes de correspondência de site, de busca e preenchimento no protocolo, e a função de preencher testada em formulários de exemplo no Edge. Testado ao vivo pelo usuário (Chrome e Firefox, 16/10/2026): lista por site, preenchimento, atalho Alt+Shift+L e menu do botão direito.
5. Instalador e lojas. ✔ Instalador 1.10.0 com `revolkov-bridge.exe` (testado numa imagem do app: responde ao protocolo e recusa extensão estranha) e registro automático pelo app (`HostRegistration`, testado com um `reg.exe` de mentira). Pacotes para as lojas: `build-extension.ps1 -Store`; o roteiro de publicação está em `docs/PUBLICAR-EXTENSAO.md`. Falta: instalar o 1.10.0 e testar, publicar nas lojas e acrescentar os IDs delas.
6. Sugestões nos campos e salvar senha (dezembro de 2026). Opcional, desligado por padrão; detalhes abaixo. Testes do protocolo (`save`), da regra de salvar (`CredentialSaveTest`, a mesma do celular) e do pacote. A lista e a barra de salvar conferidas numa página de teste no Firefox. Falta o teste ao vivo com o app e a extensão real.

## 9. Etapa 6: sugestões nos campos de login e salvar senha

O que a pessoa vê, depois de ligar **Sugerir nos campos de login** na popup:
- Ao clicar num campo de login, aparece logo abaixo dele a lista das credenciais daquele site (nome e conta). Um clique preenche usuário e senha.
- Num campo de senha sem credencial para o site, ou num cadastro/troca de senha (dois campos de senha ou `autocomplete="new-password"`), aparece **Gerar senha forte**: a senha é gerada, **gravada no cofre antes** e só então escrita nos campos de senha do formulário.
- Ao enviar um formulário de login com uma senha nova ou trocada, aparece **Salvar no REVOLKOV VAULT?** (ou **Atualizar a senha…**), também na página seguinte se o site navegar. Nada é gravado sem o clique em Salvar.

**O que muda na permissão.** Ligar a opção pede ao navegador a permissão de ler os sites (`optional_host_permissions`: só `https://*/*` e `http://*/*`). Sem ela, tudo continua como na etapa 4 (só `activeTab`). Desligar remove a permissão e o script. O script (`inline.js`) é registrado pelo background (`scripting.registerContentScripts`) só enquanto a permissão existe, e só no quadro principal (`allFrames: false`). Não há `content_scripts` nem `web_accessible_resources` fixos no manifesto; `ExtensionPackageTest` confere isso.

| Ameaça | Defesa |
|---|---|
| A página lê os nomes e contas da lista | A lista fica num Shadow DOM **fechado** criado pelo script isolado da extensão; a página não alcança o conteúdo. Ela só aparece num site em que já existe credencial (regra da seção 6). |
| A página "clica" numa credencial sozinha | Cliques e teclas só valem com `event.isTrusted` (a página não fabrica eventos assim). |
| Página falsa recebe senha de outro site | O site é sempre o endereço que o **navegador** informa ao background (`sender.url`, quadro 0, mesma origem da aba), nunca o que a página diz. Preencher só aceita uma credencial que a busca ofereceu para a mesma aba e o mesmo endereço, e o app confere de novo (`fill`). |
| O script da página recebe senhas do cofre | Não recebe. A senha vai do background direto para a página por `scripting.executeScript` (a mesma função de preenchimento da etapa 4, que confere a origem de novo). |
| Página força pedidos de salvar | Captura só em envio de verdade (`isTrusted`), no máximo um por aba a cada 2 s; nada é gravado sem o clique em Salvar. Uma senha trocada vai para o histórico, nunca some. |
| Outro site recebe a senha capturada | O pedido guardado (até 2 minutos, só na memória do background) vale para o endereço onde o formulário foi enviado. O app grava só em credencial do mesmo site e da mesma conta (`CredentialSave`). |

**Protocolo.** Pedido novo dentro da sessão cifrada: `save {url, account, password, commit}`. Com `commit: false` o app só responde o que aconteceria (`same`, `new`, `update`); com `true` grava (`added`, `updated`, `same`). Conta até 256 e senha até 512 caracteres; endereço que não é http/https recebe `bad-url`. Com o cofre bloqueado, `locked`. A barra de status do app mostra o que foi salvo.

**Limite honesto.** Um site legítimo comprometido (com script malicioso) pode ler a senha depois que ela foi preenchida nele, como acontece com qualquer gerenciador de senhas e com a digitação manual.
