# Cofres de exemplo (compatibilidade)

Gerados em 2026-10-10 com o código **anterior** às correções de robustez
(PasswordStorage original), numa pasta temporária — nunca no cofre real.
`FixtureCompatibilityTest` garante que continuam abrindo iguais. **Não
regenere** estes arquivos: o objetivo é justamente provar que arquivos antigos
continuam válidos.

| Arquivo | Formato | Senha mestre | Frase |
|---|---|---|---|
| `v2-sem-frase.dat` | v2, só slot de senha | `Fixture-Senha-1!` | — |
| `v2-com-frase.dat` | v2, senha + recuperação | `Fixture-Senha-2!` | `v2-com-frase.phrase.txt` |
| `backup.rvkv` | cópia exportada (`exportEncryptedCopy`) | `Fixture-Senha-3!` | — |

Cada um tem 3 credenciais (ver `VaultTestSupport.fixtureEntries`), com `|`,
`\`, quebras de linha (`\n` e `\r\n`) e acentos em senha e notas; a terceira
se chama `GitHub A`, `GitHub B` ou `GitHub C` conforme o arquivo.

## Formatos antigos (migração)

Gerados em 2026-10-10 por `GenLegacy.java.txt` (nesta pasta), um programa à
parte que **não usa o código do app**: só a criptografia do JDK (AES-GCM,
PBKDF2) e o Argon2id do Bouncy Castle, seguindo a descrição dos formatos em
`PasswordStorage`. Testados em `LegacyFormatMigrationTest`.

| Arquivo | Formato | Senha mestre | Linhas |
|---|---|---|---|
| `pre-cabecalho-pbkdf2.dat` | sem cabeçalho: `[salt][IV][dados]`, PBKDF2 65536 | `Fixture-Legado-0!` | 8 campos |
| `v1-pbkdf2.dat` | `RVKV` v1, PBKDF2 65536 | `Fixture-Legado-1!` | 8 campos |
| `v1-argon2id.dat` | `RVKV` v1, Argon2id m=16 MiB t=2 p=1 (diferente do atual) | `Fixture-Legado-2!` | 10 campos, com url/notas vazias |

Conteúdo: `|`, `\`, quebras de linha (`\n`, `\r\n`), acentos, "ñ", emoji,
conta vazia e senha vazia. **Também não regenere** — o objetivo é provar que
estes arquivos continuam abrindo.

Credenciais fictícias, só para teste.
