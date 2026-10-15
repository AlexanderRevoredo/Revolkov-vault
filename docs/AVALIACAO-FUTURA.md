# Avaliação: assinatura digital, Windows Hello, atualizações e navegador

Análise do que cada item envolve, sem implementação. Situação em outubro de 2026.

## 1. Assinatura digital do instalador

**Problema hoje:** sem assinatura, o Windows SmartScreen mostra "O Windows protegeu o computador / aplicativo não reconhecido". Para um produto comercial isso afasta clientes e parece malware.

**Opções:**

| Opção | Como funciona | Observações |
|---|---|---|
| Certificado de assinatura de código OV ou EV de uma autoridade (Sectigo, DigiCert, SSL.com…) | Desde 2023 a chave privada precisa ficar em hardware (token USB ou HSM na nuvem). Assina-se com `signtool` | Custo anual. O SmartScreen ainda pode avisar até o certificado ganhar "reputação" (downloads), inclusive no EV desde 2024. Exige empresa ou pessoa verificada |
| Azure Trusted Signing (Microsoft) | Assinatura como serviço na nuvem, cobrada por mês, integrada ao `signtool` e ao GitHub Actions | Geralmente o caminho mais barato e simples para quem distribui no Windows. Exige conta Azure e verificação de identidade (há restrições de país e tipo de entidade; confirmar antes) |
| Microsoft Store (MSIX) | A Store assina o pacote | Exige reempacotar como MSIX, revisão da Store e regras de sandbox |

**O que muda no projeto:** um passo de `signtool sign /tr <servidor de carimbo de tempo> /td sha256 /fd sha256` no `.exe` depois do `jpackage`. O certo é assinar também o `REVOLKOV VAULT.exe` (lançador) dentro da imagem, antes de gerar o instalador. O carimbo de tempo mantém a assinatura válida depois que o certificado vence.

**Recomendação:** antes de vender, avaliar o Azure Trusted Signing (custo e elegibilidade). Se não for elegível, um certificado OV em nuvem (HSM) do próprio fornecedor, que dá para usar no GitHub Actions sem token físico.

## 2. Desbloqueio com Windows Hello

**Ideia:** abrir o cofre com rosto, digital ou PIN do Windows em vez de digitar a senha mestre toda vez.

**Como fazer direito (sem enfraquecer a criptografia):** o Hello não "dá" uma senha. O caminho seguro é guardar uma **cópia da chave do cofre (DEK) protegida pelo Windows**, liberada só depois da confirmação do Hello:
- API `Windows.Security.Credentials.KeyCredentialManager`: cria uma chave presa ao TPM; a assinatura de um desafio fixo vira, por derivação, a chave que embrulha a DEK. Esse embrulho seria um **terceiro slot** no arquivo (além da senha e da frase), parecido com o da frase de recuperação.
- Alternativa mais simples: DPAPI (`CryptProtectData`) com confirmação pelo Hello. A proteção fica presa à conta do Windows, e não ao TPM.

**Custo:** o Java não acessa essas APIs diretamente. Precisaria de JNA/FFM (Java 22+ tem a API final de acesso nativo; no 21 ela ainda é prévia) ou de um pequeno executável auxiliar em C#. Isso é código nativo dentro de um cofre de senhas: exige cuidado e testes em máquinas sem TPM ou sem Hello.

**Cuidados:**
- A senha mestre continua obrigatória periodicamente (ex.: a cada 7 dias e após reiniciar), como fazem outros gerenciadores.
- Trocar a senha mestre ou restaurar um backup invalida o slot do Hello.
- Quem tem acesso à conta do Windows desbloqueada passa a abrir o cofre com o PIN do Windows. Isso precisa estar claro na tela de ativação.

**Recomendação:** vale para uma versão comercial, mas só depois da assinatura digital e da separação do `MainApp`. Começar por um protótipo isolado (Java 21 + JNA) do slot com `KeyCredentialManager`.

## 3. Aviso de nova versão

**Opção mais simples e privada:** ao abrir (no máximo uma vez por dia, e com opção de desligar), buscar um arquivo pequeno e público com a versão mais recente, por exemplo `latest.json` num GitHub Release ou num site próprio, e mostrar "Versão X disponível" com um link para a página de download. **Sem baixar nem instalar nada sozinho.**

**Cuidados:**
- Nada do cofre vai na requisição. Só o pedido HTTPS em si, que revela o IP e o fato de usar o app. Isso deve constar na política de privacidade.
- Atualização automática (baixar e rodar o instalador) só com o instalador assinado e a assinatura **conferida pelo app** antes de executar. Do contrário, quem controlar o servidor ou a rede consegue instalar qualquer coisa na máquina do cliente.
- Como o repositório é privado, o `latest.json` precisa ficar num lugar público.

**Recomendação:** fazer só o aviso (sem atualizar sozinho), desligável, depois da assinatura digital.

## 4. Extensão de navegador e preenchimento automático (fase futura)

Adiado, como combinado. Registro do que exigirá:
- Uma extensão (Chrome/Edge/Firefox) que conversa com o app pelo **Native Messaging** (o navegador inicia um processo local; nada passa pela internet).
- Pareamento seguro entre extensão e app, para que outra extensão ou outro programa não peça senhas. Isso exige confirmação no app e um canal autenticado.
- Correspondência de site por domínio (cuidado com subdomínios e phishing por domínios parecidos). O campo `url` de cada credencial já existe e serviria de base.
- Publicação e revisão nas lojas das extensões.

É o maior dos quatro itens, e o que mais aumenta a superfície de ataque. Faz sentido só depois dos três acima.
