<p align="center">
  <img src="src/main/resources/icons/icon-128.png" width="120" alt="Logo do Revolkov Vault">
</p>

<h1 align="center">REVOLKOV VAULT</h1>

<p align="center">
  Cofre local de senhas para Windows e Linux, em Java e JavaFX. Tudo fica criptografado neste computador — sem conta, sem servidor, sem nuvem.
</p>

<p align="center">
  <a href="https://github.com/AlexanderRevoredo/Revolkov-vault/actions/workflows/build.yml"><img src="https://github.com/AlexanderRevoredo/Revolkov-vault/actions/workflows/build.yml/badge.svg" alt="Build e testes"></a>
  <img src="https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white" alt="Java 21">
  <img src="https://img.shields.io/badge/JavaFX-21.0.2-2C54A3?logo=java&logoColor=white" alt="JavaFX 21.0.2">
  <img src="https://img.shields.io/badge/Argon2id%20%2B%20AES--256--GCM-22C55E" alt="Argon2id + AES-256-GCM">
</p>

---

## Sobre

O REVOLKOV VAULT guarda credenciais, notas seguras e códigos de verificação em duas etapas num único arquivo criptografado, no computador da pessoa. Não existe conta online nem sincronização: a única coisa que sai do computador é, se a pessoa ligar, a verificação de vazamentos (anônima, ver [Privacidade](#privacidade)).

A versão do produto está no `pom.xml` e aparece em **Ajuda** dentro do app.

---

## Funcionalidades

**Cofre**
- Credenciais com serviço, conta, senha, site, notas, **etiquetas**, **favorita** e **campos personalizados** (PIN, número do cliente…, com opção "oculto").
- **Notas seguras**: registros só de texto, sem conta nem senha.
- **Histórico de senhas**: as 10 últimas senhas de cada credencial, com a data em que foram trocadas.
- **Lixeira**: o que é excluído fica 30 dias, com restaurar e excluir de vez.
- Busca (nome, conta, site, etiquetas, campos visíveis), filtro por favoritas, notas ou etiqueta, e ordenação.
- Datas de criação e alteração de cada registro.

**Códigos 2FA (TOTP)** — opcional, pode ser desligado em Configurações
- Gera o código de 6–8 dígitos com contagem regressiva, a partir da chave secreta ou do link `otpauth://` que o site mostra (RFC 6238; SHA-1/256/512).
- A chave nunca volta a aparecer na tela. Um aviso explica que guardar senha e 2FA juntos deixa o segundo fator menos independente.

**Gerador de senhas**
- `SecureRandom`, 4 a 64 caracteres, grupos de caracteres escolhidos, opção sem caracteres ambíguos e frase-senha (palavras da lista BIP-39).
- Medidor de força por estimativa de entropia, que reconhece senhas comuns, repetições, sequências e vizinhos de teclado.

**Segurança da sessão**
- **Desbloqueio com Windows Hello** (PIN, rosto ou digital), opcional e desligado por padrão: um atalho neste computador. A senha mestre continua valendo e volta a ser pedida a cada 7 dias.
- Bloqueio automático por inatividade (padrão 5 min) e bloqueio manual (Ctrl+L).
- Mostrar ou copiar uma senha pede a senha mestre de novo.
- A área de transferência é limpa no prazo escolhido (padrão 1 min) e a cópia fica fora do histórico do Windows (Win+V).
- Tentativas erradas de desbloqueio têm espera crescente (30 s até 1 h).
- Uma única instância do app por cofre.

**Recuperação e backups**
- **Frase de recuperação** de 10 palavras (BIP-39) que abre o cofre se a senha mestre for esquecida.
- Troca de senha mestre.
- Backup criptografado (`.rvkv`) com verificação depois de gravar; **backup automático** opcional numa pasta escolhida (ao bloquear/fechar, se o cofre mudou; guarda as 10 mais recentes); restaurar e verificar um backup.
- Página Backups mostra se o último backup ainda tem tudo o que está no cofre.

**Segurança das senhas**
- Página Segurança com senhas vazadas, repetidas e fracas, cada uma levando à credencial.
- Verificação de vazamentos no Have I Been Pwned (desligada por padrão; manual, semanal ou mensal).

**Importar e exportar**
- Importação de CSV do Bitwarden, KeePassXC, 1Password, LastPass, Proton Pass, Chrome/Edge e Firefox, com prévia, mapeamento de colunas e tratamento de duplicadas.
- Exportação CSV no formato do Bitwarden (com aviso de que o arquivo sai sem criptografia), e opção de **apagar com segurança** o arquivo depois de importar ou exportar.

**Interface**
- Tema claro e escuro; português, inglês e espanhol.
- Navegação por teclado (Tab percorre toda a tela; F1 lista os atalhos) e nomes acessíveis para leitor de tela.
- Layout que se adapta à janela estreita e às escalas do Windows.

---

## Segurança

### Criptografia

| Item | Como é feito |
|---|---|
| Derivação de chave | **Argon2id** (64 MiB, 3 passagens, paralelismo 1), via Bouncy Castle em Java puro. Cofres antigos com PBKDF2 são lidos e migrados para Argon2id na abertura seguinte. |
| Conteúdo | **AES-256-GCM** (criptografia autenticada): senha errada ou arquivo adulterado são detectados. IV novo a cada gravação. |
| Chave do cofre | Uma chave de dados aleatória (DEK) cifra o conteúdo. Ela é guardada "embrulhada" duas vezes: pela senha mestre e, se configurada, pela frase de recuperação. Trocar a senha mestre não recifra o conteúdo. |
| Windows Hello | Uma chave do Windows Hello (`KeyCredentialManager`, protegida pelo TPM quando há) assina um desafio aleatório; da assinatura sai a chave que embrulha uma terceira cópia da DEK, em `hello.dat`. O `vault.dat` não muda, e backups não levam esse acesso. Trocar a senha mestre, restaurar um backup ou recuperar pela frase apaga o `hello.dat` e a chave do Windows. |
| Aleatoriedade | `SecureRandom` para senhas, chaves, salts e IVs. |

### Privacidade

- Nenhum dado do cofre sai do computador.
- A verificação de vazamentos usa **k-anonimato**: só os 5 primeiros caracteres do hash SHA-1 da senha vão para `api.pwnedpasswords.com`; a comparação acontece localmente. Fica desligada até a pessoa ligar.
- Não há telemetria. O log de diagnóstico (`logs/`) fica só no computador e não grava senhas nem o conteúdo do cofre.
- Os avatares são iniciais desenhadas localmente: o app não busca logos nem favicons na internet.

### Limitações conhecidas

> [!WARNING]
> - **Esqueceu a senha mestre e não configurou a frase de recuperação?** O cofre não pode ser aberto por ninguém.
> - Com o cofre desbloqueado, as credenciais estão descriptografadas na memória do processo (como em qualquer gerenciador de senhas local).
> - Limpar a área de transferência não apaga cópias que outros programas de histórico já tenham guardado.
> - "Apagar com segurança" não alcança cópias em SSD, pendrive ou pastas sincronizadas com a nuvem.
> - Guardar o 2FA no mesmo cofre que a senha reduz a proteção do segundo fator.
> - Com o Windows Hello ligado, quem souber o seu PIN do Windows e estiver neste computador também abre o cofre (até o prazo de 7 dias vencer).
> - O instalador ainda **não tem assinatura digital**: o Windows SmartScreen mostra "aplicativo não reconhecido".
> - O código não passou por auditoria de segurança independente.
> - Versões anteriores à 1.8 não abrem um cofre salvo pela 1.8 (o conteúdo passou a ser gravado num formato novo, v3). Atualizar é seguro; voltar para uma versão antiga, não.

---

## Onde os dados ficam

Tudo fica em `%USERPROFILE%\password-manager\` no Windows e em `~/password-manager/` no Linux, com acesso só do dono (fora da pasta de instalação — desinstalar ou atualizar o app não toca no cofre):

| Arquivo | O que é |
|---|---|
| `vault.dat` | O cofre criptografado. |
| `vault.bak` | A versão anterior do cofre, de antes da última gravação (recuperação de uma gravação interrompida). |
| `vault.pre-restore.bak` | O cofre de antes da última restauração de backup. |
| `settings.properties` | Preferências (tema, idioma, prazos). Não contém dados do cofre. |
| `hello.dat` | Só com o Windows Hello ligado: a cópia da chave do cofre que o Windows Hello abre (sem ele, não serve para nada). |
| `vault.lock` | Trava de instância única (vazio). |
| `logs/` | Log de diagnóstico, sem dados sensíveis. |

### Formato do `vault.dat`

Cabeçalho `RVKV` + versão do arquivo (2) + dois "slots" (senha mestre e frase de recuperação), cada um com parâmetros do Argon2id, salt e a DEK embrulhada; depois, o conteúdo cifrado com AES-256-GCM.

Decifrado, o conteúdo tem **uma linha JSON por registro** (formato interno v3: identificador estável, datas, tipo, histórico, etiquetas, campos, 2FA, lixeira) e linhas de metadados que começam com `\@` (último backup, resumo da verificação de vazamentos). Campos que a versão não conhece são preservados intactos, para uma versão mais antiga não apagar o que uma mais nova gravou. Linhas antigas (texto separado por `|`) continuam sendo lidas.

---

## Download (Windows)

1. Na página [Releases](https://github.com/AlexanderRevoredo/Revolkov-vault/releases), baixe `REVOLKOV VAULT-<versão>.exe`.
2. Execute e siga o assistente (não precisa instalar Java).
3. O SmartScreen vai avisar que o app não é reconhecido (ver [Limitações](#limitações-conhecidas)): **Mais informações → Executar assim mesmo**.

Na primeira execução o app pede para criar a senha mestre (mínimo 12 caracteres) e oferece configurar a frase de recuperação.

## Linux (Ubuntu 24.04)

Gere os pacotes com `./package-linux.sh` (ver [docs/INSTALADOR.md](docs/INSTALADOR.md#linux)) e use um dos dois:

```bash
sudo apt install ./dist/revolkov-vault_<versão>_amd64.deb   # instala, com o Java dentro
java -jar dist/revolkov-vault-<versão>-linux.jar            # sem instalar; precisa do Java 21
```

Diferenças em relação ao Windows: não há Windows Hello, e a integração com o navegador só funciona no app instalado pelo `.deb`.

---

## Desenvolvimento

### Pré-requisitos

- JDK 21 e Maven 3.9+.
- Para gerar o instalador: WiX Toolset 3.14 (ver [docs/INSTALADOR.md](docs/INSTALADOR.md)).
- O auxiliar do Windows Hello (`revolkov-hello.exe`, em C#) é compilado por `build-hello.ps1` com o compilador do .NET Framework que já vem no Windows; os scripts do instalador o chamam sozinhos. Sem ele, o app funciona normalmente e a opção do Windows Hello não aparece.

### Comandos

```bash
mvn clean javafx:run   # roda o app
mvn verify             # compila e roda todos os testes
```

Os testes nunca usam o cofre real: o Maven desvia a pasta do cofre para `target/` (propriedade `vault.dir`), e cada teste usa uma pasta temporária. O GitHub Actions roda `mvn verify` no Windows a cada push ([`.github/workflows/build.yml`](.github/workflows/build.yml)).

### Instalador

Ver [docs/INSTALADOR.md](docs/INSTALADOR.md): passo a passo, versão, como atualizar sem perder o cofre e o build de avaliação (teste com prazo).

### Estrutura

```
src/main/java/com/revolkov/vault/
├── Launcher.java        ponto de entrada do .exe (contorna uma limitação do empacotamento do JavaFX)
├── MainApp.java         janela, navegação, lista do cofre, bloqueio, área de transferência
├── AppContext.java      o que uma parte separada pode pedir ao app (textos, cofre, gravar, navegar…)
├── VaultOpening.java    abrir o cofre: primeira execução, desbloqueio, recuperação pela frase, redefinição
├── MasterPasswordDialogs.java  criar, confirmar e trocar a senha mestre
├── RecoveryPhraseScreen.java   mostrar, conferir e imprimir a frase de recuperação
├── DetailPane.java      painel de detalhes da credencial (histórico, campos, 2FA, nota, vazamento)
├── CredentialForm.java  formulário de credencial e nota (gerador, força, 2FA, campos, salvar)
├── SecurityPage.java    página Segurança (vazamentos, "Precisam de atenção", acesso)
├── LeakCheckState.java  estado da verificação de vazamentos nesta sessão
├── BackupPage.java      página Backups
├── BackupActions.java   criar/restaurar/verificar backup, backup automático, exportar CSV
├── ImportDialog.java    importar CSV de outro gerenciador
├── TrashPage.java       página Lixeira
├── SettingsPage.java    página Configurações (tema, idioma, bloqueio, área de transferência, 2FA, Windows Hello)
├── HelpPage.java        página Ajuda e atalhos (F1)
├── Dialogs.java         diálogos de erro/aviso/informação e regras comuns das confirmações
├── Widgets.java         peças visuais pequenas (botão de ícone, linha de detalhe, selo, dica)
├── model/               PasswordEntry (registro), CustomField, PasswordHistoryItem, EntryJson (JSON escrito à mão)
├── service/             criptografia, armazenamento, backup, importação/exportação, TOTP, gerador,
│                        medidor de força, verificação de vazamentos, Windows Hello, preferências, log, trava…
└── ui/                  AppIcons (ícones desenhados no código), UnlockPane
native/windows-hello/    HelloHelper.cs: auxiliar do Windows Hello (compilado por build-hello.ps1)
src/main/resources/      CSS (style.css + light.css), textos (messages_pt/en/es), ícones, listas de palavras
src/main/resources-filtered/app-version.properties   versão gerada a partir do pom.xml
src/test/java/           testes JUnit 5 (criptografia, formato, migrações, backup, importação, TOTP…)
```

A lógica que dá para testar sem tela fica em `service/` e `model/`, com testes. A interface foi tirada do `MainApp` em etapas (Configurações, Backups, Segurança, painel de detalhes, formulário, fluxos de abertura): cada parte é uma classe que só conhece a `AppContext`. O `MainApp` ficou com o que é da janela em si — navegação, lista do cofre, bloqueio e área de transferência.

---

## Roadmap

- [x] Criptografia com Argon2id + AES-256-GCM, frase de recuperação, troca de senha mestre.
- [x] Backups verificados, backup automático, restauração.
- [x] Lixeira, histórico de senhas, favoritas, etiquetas, campos personalizados, notas seguras, 2FA.
- [x] Testes automatizados e build contínuo.
- [x] Separar `MainApp` em componentes menores.
- [ ] Assinatura digital do instalador.
- [x] Desbloqueio com Windows Hello.
- [ ] Aviso de nova versão disponível.
- [ ] Extensão de navegador e preenchimento automático (fase futura).

---

## Autor

Desenvolvido por **Alexander Revoredo** — [@AlexanderRevoredo](https://github.com/AlexanderRevoredo)
