package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Cuida de ler e gravar a lista de credenciais em disco, sempre de forma
 * CRIPTOGRAFADA. É a única classe que sabe onde e como os dados ficam salvos
 * — o resto do app só chama loadAll()/saveAll().
 *
 * O arquivo fica em: C:\Users\<usuário>\password-manager\vault.dat
 * (fora da pasta do projeto, para não se perder ao recompilar o código).
 *
 * FORMATO ATUAL (v2) — CHAVE DE CONTEÚDO EMBRULHADA:
 *
 * Desde a frase de recuperação, o cofre NÃO cifra mais o conteúdo direto com
 * uma chave derivada da senha mestre. Em vez disso:
 *
 *   - existe uma "dek" (data encryption key) ALEATÓRIA, que cifra o conteúdo;
 *   - a dek fica gravada "embrulhada" (cifrada) por 1 ou 2 SLOTS: sempre um
 *     slot de senha mestre, e opcionalmente um slot de frase de recuperação.
 *
 * Isso é o que permite recuperação DE VERDADE: quem tem a frase consegue
 * destravar a MESMA dek, logo recupera as credenciais reais — não é um reset.
 * Trocar a senha mestre (ou o KDF) vira só reembrulhar a dek com um slot novo;
 * o conteúdo cifrado nunca precisa ser tocado de novo.
 *
 *     [ "RVKV" 4B ][ versão=2 1B ][ tem slot de recuperação? 1B ]
 *     [ slot de senha mestre (89B) ][ slot de recuperação (89B), se existir ]
 *     [ IV(12B) + conteúdo cifrado com a dek + tag ]
 *
 *     onde cada SLOT (89 bytes) é:
 *     [ algoritmo 1B ][ p1 4B ][ p2 4B ][ p3 4B ][ salt 16B ][ dek embrulhada 60B ]
 *
 * FORMATO ANTERIOR (v1) — ainda aceito na leitura, migrado automaticamente:
 *
 *     [ "RVKV" 4B ][ versão=1 1B ][ algoritmo 1B ][ p1 4B ][ p2 4B ][ p3 4B ]
 *     [ salt 16B ][ IV 12B ][ conteúdo cifrado DIRETO com a chave da senha + tag ]
 *
 * FORMATO MAIS ANTIGO ainda, de antes do cabeçalho existir:
 *
 *     [ salt 16B ][ IV 12B ][ dados + tag ]     -> PBKDF2, 65536 iterações
 *
 * Um arquivo v1/antigo é aberto com a senha mestre, uma dek nova é sorteada, o
 * conteúdo é recifrado com ela, e o resultado é gravado já em v2 — na mesma
 * hora, dentro de unlock(). Depois disso o cofre passa a poder ganhar uma
 * frase de recuperação (ver generateRecoveryPhrase()).
 *
 * Depois de descriptografado, o conteúdo é uma credencial por linha, campos
 * separados por "|" (ver PasswordEntry.toLine()).
 */
public class PasswordStorage {

    /** Assinatura que identifica os formatos com cabeçalho (v1 e v2). */
    private static final byte[] MAGIC = {'R', 'V', 'K', 'V'};
    /** Formato antigo: 1 chave só, deriva o conteúdo direto da senha mestre. */
    private static final byte FORMAT_VERSION_V1 = 1;
    /** Formato atual: dek aleatória, embrulhada por 1-2 slots. */
    private static final byte FORMAT_VERSION_V2 = 2;
    /** magic (4) + versão (1) + algoritmo (1) + três parâmetros (4 cada) — só do formato v1. */
    private static final int HEADER_LENGTH_V1 = MAGIC.length + 1 + 1 + 3 * 4;
    /** algoritmo (1) + três parâmetros (4 cada) + salt (16) + dek embrulhada (60) — um slot v2. */
    private static final int SLOT_LENGTH = 1 + 3 * 4 + VaultCrypto.SALT_LENGTH + VaultCrypto.WRAPPED_KEY_LENGTH;

    private final Path dir;
    private final Path vaultFile;
    private final Path backupVaultFile;
    private final Path legacyPlainTextFile;

    // A dek NUNCA muda depois que o cofre é aberto ou criado: trocar a senha
    // mestre, migrar o KDF ou (des)configurar a frase de recuperação só troca
    // COMO a dek está embrulhada, nunca o conteúdo cifrado com ela.
    private final SecretKey dek;
    private Slot passwordSlot;
    private Slot recoverySlot; // null = cofre ainda sem frase de recuperação configurada
    private SecretKey passwordWrapKey; // chave derivada da senha mestre atual — cache pra matchesPassword()
    private byte[] encryptedPayload; // IV + conteúdo cifrado com a dek + tag (o que fica gravado após os slots)
    private boolean openedFromBackup; // ver wasOpenedFromBackup()

    private PasswordStorage(Path dir, SecretKey dek, Slot passwordSlot, Slot recoverySlot,
                             SecretKey passwordWrapKey, byte[] encryptedPayload) {
        this.dir = dir;
        this.vaultFile = dir.resolve("vault.dat");
        this.backupVaultFile = dir.resolve("vault.bak");
        this.legacyPlainTextFile = dir.resolve("passwords.txt");
        this.dek = dek;
        this.passwordSlot = passwordSlot;
        this.recoverySlot = recoverySlot;
        this.passwordWrapKey = passwordWrapKey;
        this.encryptedPayload = encryptedPayload;
    }

    /** Um slot: como uma senha (mestre ou frase de recuperação) embrulha a dek. */
    private record Slot(VaultCrypto.KdfParams params, byte[] salt, byte[] wrappedDek) {
    }

    /**
     * Pasta onde ficam os arquivos do app, dentro da pasta do usuário.
     *
     * A propriedade de sistema "vault.dir" troca essa pasta — existe para os
     * testes automatizados trabalharem numa pasta descartável e NUNCA tocarem
     * no cofre real. Sem ela (uso normal), nada muda.
     */
    public static Path defaultDirectory() {
        String override = System.getProperty("vault.dir");
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        return Path.of(System.getProperty("user.home"), "password-manager");
    }

    /**
     * O arquivo do cofre existe mas não pôde ser lido como cofre: truncado,
     * corrompido, de uma versão mais nova do app, ou erro de leitura do disco.
     * Diferente de {@link VaultCrypto.WrongPasswordException}: aqui a senha
     * pode até estar certa — o problema é o arquivo.
     */
    public static class VaultFileException extends Exception {
        public enum Reason { CORRUPT, NEWER_VERSION, IO }

        private final Reason reason;

        public VaultFileException(Reason reason, String detail) {
            super(detail);
            this.reason = reason;
        }

        public VaultFileException(Reason reason, String detail, Throwable cause) {
            super(detail, cause);
            this.reason = reason;
        }

        public Reason reason() {
            return reason;
        }
    }

    /** Não foi possível ler o antigo passwords.txt — ele NÃO foi apagado. */
    public static class LegacyImportException extends Exception {
        private final Path file;

        public LegacyImportException(Path file, Throwable cause) {
            super(String.valueOf(cause.getMessage()), cause);
            this.file = file;
        }

        public Path file() {
            return file;
        }
    }

    /** true se já existe um cofre criptografado criado nesta máquina. */
    public static boolean vaultExists() {
        return Files.exists(defaultDirectory().resolve("vault.dat"));
    }

    /** Como a senha mestre deste cofre foi derivada — usado só para diagnóstico. */
    public String kdfDescription() {
        return passwordSlot.params().describe();
    }

    /** true se este cofre já tem uma frase de recuperação configurada. */
    public boolean hasRecoveryPhrase() {
        return recoverySlot != null;
    }

    /**
     * Copia o arquivo do cofre, byte a byte, para o destino escolhido pelo
     * usuário — é isso que vira o "backup".
     *
     * De propósito, este método NUNCA descriptografa nada: o vault.dat já é
     * cabeçalho (slots) + conteúdo criptografado, então uma cópia crua do
     * arquivo já é, sozinha, um backup completo e restaurável — quem tiver a
     * senha mestre OU a frase de recuperação certas abre esse arquivo do
     * mesmo jeito que abre o original. Não existe, em nenhum momento, uma
     * versão em texto puro das senhas passando por aqui.
     */
    public void exportEncryptedCopy(Path destination) throws IOException {
        Files.copy(vaultFile, destination, StandardCopyOption.REPLACE_EXISTING);
    }

    // ------------------------------------------------------------------
    // Leitura e escrita do cabeçalho
    // ------------------------------------------------------------------

    /** Um arquivo do formato v1 (ou mais antigo) já separado em suas partes. */
    private record LegacyVaultFile(VaultCrypto.KdfParams params, byte[] salt, byte[] payload) {
    }

    /** Um arquivo do formato v2 já separado em suas partes. */
    private record VaultFileV2(Slot passwordSlot, Slot recoverySlot, byte[] payload) {
    }

    private static boolean isV2(byte[] fileBytes) {
        return fileBytes.length >= MAGIC.length + 1
                && Arrays.equals(Arrays.copyOfRange(fileBytes, 0, MAGIC.length), MAGIC)
                && fileBytes[MAGIC.length] == FORMAT_VERSION_V2;
    }

    /**
     * Separa um arquivo v1 (ou mais antigo) em cabeçalho, salt e dados.
     *
     * Se não encontrar a assinatura "RVKV" no começo, assume o formato mais
     * antigo de todos. A chance de um salt aleatório começar exatamente com
     * esses quatro bytes é de 1 em 4 bilhões, e some assim que o arquivo é
     * migrado.
     */
    private static LegacyVaultFile parseLegacy(byte[] fileBytes) throws VaultFileException {
        boolean temCabecalho = fileBytes.length >= MAGIC.length + 1
                && Arrays.equals(Arrays.copyOfRange(fileBytes, 0, MAGIC.length), MAGIC);

        if (!temCabecalho) {
            requireLength(fileBytes, VaultCrypto.SALT_LENGTH + MIN_PAYLOAD_LENGTH);
            byte[] salt = Arrays.copyOfRange(fileBytes, 0, VaultCrypto.SALT_LENGTH);
            byte[] payload = Arrays.copyOfRange(fileBytes, VaultCrypto.SALT_LENGTH, fileBytes.length);
            return new LegacyVaultFile(VaultCrypto.KdfParams.legacyPbkdf2(), salt, payload);
        }

        byte version = fileBytes[MAGIC.length];
        if (version != FORMAT_VERSION_V1) {
            throw new VaultFileException(VaultFileException.Reason.NEWER_VERSION,
                    "Cofre gravado por uma versão mais nova do app (formato " + version + ").");
        }
        requireLength(fileBytes, HEADER_LENGTH_V1 + VaultCrypto.SALT_LENGTH + MIN_PAYLOAD_LENGTH);
        ByteBuffer buffer = ByteBuffer.wrap(fileBytes, MAGIC.length + 1, HEADER_LENGTH_V1 - MAGIC.length - 1);
        int algorithmId = buffer.get() & 0xFF;
        int p1 = buffer.getInt();
        int p2 = buffer.getInt();
        int p3 = buffer.getInt();
        VaultCrypto.KdfParams params = checkedParams(algorithmId, p1, p2, p3);

        byte[] salt = Arrays.copyOfRange(fileBytes, HEADER_LENGTH_V1, HEADER_LENGTH_V1 + VaultCrypto.SALT_LENGTH);
        byte[] payload = Arrays.copyOfRange(fileBytes, HEADER_LENGTH_V1 + VaultCrypto.SALT_LENGTH, fileBytes.length);
        return new LegacyVaultFile(params, salt, payload);
    }

    private static VaultFileV2 parseV2(byte[] fileBytes) throws VaultFileException {
        int offset = MAGIC.length + 1;
        requireLength(fileBytes, offset + 1 + SLOT_LENGTH + MIN_PAYLOAD_LENGTH);
        byte flag = fileBytes[offset];
        if (flag != 0 && flag != 1) {
            throw new VaultFileException(VaultFileException.Reason.CORRUPT,
                    "Cabeçalho do cofre inválido (indicador de slot " + flag + ").");
        }
        boolean temRecuperacao = flag == 1;
        offset += 1;
        if (temRecuperacao) {
            requireLength(fileBytes, offset + 2 * SLOT_LENGTH + MIN_PAYLOAD_LENGTH);
        }
        Slot passwordSlot = readSlot(fileBytes, offset);
        offset += SLOT_LENGTH;
        Slot recoverySlot = null;
        if (temRecuperacao) {
            recoverySlot = readSlot(fileBytes, offset);
            offset += SLOT_LENGTH;
        }
        byte[] payload = Arrays.copyOfRange(fileBytes, offset, fileBytes.length);
        return new VaultFileV2(passwordSlot, recoverySlot, payload);
    }

    /** Quem chama já garantiu (requireLength) que o slot inteiro cabe no arquivo. */
    private static Slot readSlot(byte[] fileBytes, int offset) throws VaultFileException {
        ByteBuffer buffer = ByteBuffer.wrap(fileBytes, offset, 1 + 3 * 4);
        int algorithmId = buffer.get() & 0xFF;
        int p1 = buffer.getInt();
        int p2 = buffer.getInt();
        int p3 = buffer.getInt();
        VaultCrypto.KdfParams params = checkedParams(algorithmId, p1, p2, p3);
        int saltStart = offset + 1 + 3 * 4;
        byte[] salt = Arrays.copyOfRange(fileBytes, saltStart, saltStart + VaultCrypto.SALT_LENGTH);
        int wrappedStart = saltStart + VaultCrypto.SALT_LENGTH;
        byte[] wrappedDek = Arrays.copyOfRange(fileBytes, wrappedStart, wrappedStart + VaultCrypto.WRAPPED_KEY_LENGTH);
        return new Slot(params, salt, wrappedDek);
    }

    /** Menor conteúdo cifrado possível: IV + tag do GCM (cofre vazio). */
    private static final int MIN_PAYLOAD_LENGTH = VaultCrypto.IV_LENGTH + 16;

    private static void requireLength(byte[] fileBytes, int minimum) throws VaultFileException {
        if (fileBytes.length < minimum) {
            throw new VaultFileException(VaultFileException.Reason.CORRUPT,
                    "Arquivo do cofre incompleto (" + fileBytes.length + " de pelo menos " + minimum + " bytes).");
        }
    }

    /**
     * Confere os parâmetros de KDF lidos do arquivo ANTES de usá-los: um
     * algoritmo desconhecido viraria IllegalStateException lá no deriveKey, e
     * um número absurdo (byte trocado no disco) pediria gigabytes de memória
     * ao Argon2. Os limites são bem acima de qualquer valor que o app grava.
     */
    private static VaultCrypto.KdfParams checkedParams(int algorithmId, int a, int b, int c) throws VaultFileException {
        boolean ok = switch (algorithmId) {
            case VaultCrypto.KDF_PBKDF2_SHA256 -> a >= 1 && a <= 10_000_000;
            case VaultCrypto.KDF_ARGON2ID -> a >= 8 && a <= 4 * 1024 * 1024 && b >= 1 && b <= 100 && c >= 1 && c <= 64;
            default -> false;
        };
        if (!ok) {
            throw new VaultFileException(VaultFileException.Reason.CORRUPT,
                    "Parâmetros de derivação inválidos ou desconhecidos no cofre (algoritmo " + algorithmId + ").");
        }
        return new VaultCrypto.KdfParams(algorithmId, a, b, c);
    }

    private static void writeSlot(ByteBuffer buffer, Slot slot) {
        buffer.put((byte) slot.params().algorithmId());
        buffer.putInt(slot.params().a());
        buffer.putInt(slot.params().b());
        buffer.putInt(slot.params().c());
        buffer.put(slot.salt());
        buffer.put(slot.wrappedDek());
    }

    /** Monta os bytes do arquivo v2: cabeçalho (1-2 slots) + conteúdo cifrado. */
    private byte[] buildV2(byte[] payload) {
        int size = MAGIC.length + 1 + 1 + SLOT_LENGTH + (recoverySlot != null ? SLOT_LENGTH : 0) + payload.length;
        ByteBuffer buffer = ByteBuffer.allocate(size);
        buffer.put(MAGIC);
        buffer.put(FORMAT_VERSION_V2);
        buffer.put((byte) (recoverySlot != null ? 1 : 0));
        writeSlot(buffer, passwordSlot);
        if (recoverySlot != null) {
            writeSlot(buffer, recoverySlot);
        }
        buffer.put(payload);
        return buffer.array();
    }

    // ------------------------------------------------------------------
    // Abertura do cofre
    // ------------------------------------------------------------------

    /**
     * Abre um cofre JÁ EXISTENTE usando a senha mestre digitada.
     *
     * Lê o cabeçalho para saber COMO a dek foi embrulhada (ou, num cofre
     * antigo, como o conteúdo foi cifrado direto), refaz a derivação e tenta
     * desembrulhar/descriptografar. Se a senha estiver errada, a verificação
     * da tag do AES-GCM falha e uma WrongPasswordException é lançada — ou
     * seja, o próprio arquivo criptografado funciona como verificação da
     * senha, sem precisar de nenhum arquivo separado guardando hash.
     *
     * Se o cofre estiver num formato antigo (v1 ou anterior), ele é
     * REGRAVADO em v2 aqui mesmo, aproveitando que a senha em texto está em
     * mãos. A versão anterior do arquivo continua disponível em vault.bak.
     */
    public static PasswordStorage unlock(char[] masterPassword)
            throws VaultCrypto.WrongPasswordException, VaultFileException {
        Path dir = defaultDirectory();
        Path vaultFile = dir.resolve("vault.dat");
        Path backupFile = dir.resolve("vault.bak");
        byte[] primaryBytes;
        try {
            primaryBytes = Files.readAllBytes(vaultFile);
        } catch (IOException e) {
            throw new VaultFileException(VaultFileException.Reason.IO, String.valueOf(e.getMessage()), e);
        }
        try {
            return openAndMigrate(dir, primaryBytes, masterPassword);
        } catch (VaultCrypto.WrongPasswordException | VaultFileException primaryFailure) {
            // O arquivo principal não abriu (senha errada OU arquivo danificado
            // — com o cabeçalho truncado não dá nem para saber qual). Antes de
            // desistir, tenta o backup: ele existe justamente para o caso de
            // uma gravação interrompida.
            if (!Files.exists(backupFile)) {
                throw primaryFailure;
            }
            PasswordStorage fromBackup;
            try {
                fromBackup = openAndMigrate(dir, Files.readAllBytes(backupFile), masterPassword);
            } catch (IOException | VaultCrypto.WrongPasswordException | VaultFileException backupFailure) {
                throw primaryFailure;
            }
            // Abriu pelo vault.bak: o vault.dat danificado é guardado à parte
            // ANTES que o próximo save o jogue por cima do vault.bak (writeRaw
            // sempre copia o vault.dat atual para lá) — pode ter dados mais
            // novos que valha a pena tentar recuperar.
            fromBackup.openedFromBackup = true;
            try {
                Files.copy(vaultFile, dir.resolve("vault.damaged-" + System.currentTimeMillis() + ".dat"),
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                // Sem a cópia, o pior é perder um arquivo que já não abria.
            }
            return fromBackup;
        }
    }

    /**
     * true se unlock() não conseguiu abrir o vault.dat e caiu para o
     * vault.bak — a tela deve avisar que alterações recentes podem faltar.
     */
    public boolean wasOpenedFromBackup() {
        return openedFromBackup;
    }

    private static PasswordStorage openAndMigrate(Path dir, byte[] fileBytes, char[] masterPassword)
            throws VaultCrypto.WrongPasswordException, VaultFileException {
        if (isV2(fileBytes)) {
            return openV2(dir, fileBytes, masterPassword);
        }
        return migrateLegacyToV2(dir, fileBytes, masterPassword);
    }

    private static PasswordStorage openV2(Path dir, byte[] fileBytes, char[] masterPassword)
            throws VaultCrypto.WrongPasswordException, VaultFileException {
        VaultFileV2 parsed = parseV2(fileBytes);
        SecretKey wrapKey = VaultCrypto.deriveKey(
                masterPassword, parsed.passwordSlot().salt(), parsed.passwordSlot().params());
        // Se a senha estiver errada, desembrulhar a dek falha aqui.
        byte[] dekBytes = VaultCrypto.decryptBytes(parsed.passwordSlot().wrappedDek(), wrapKey);
        SecretKey dek = new SecretKeySpec(dekBytes, "AES");
        Arrays.fill(dekBytes, (byte) 0);
        // A senha está certa; agora confere que o CONTEÚDO também abre e é
        // legível. Sem isso, um conteúdo danificado só estouraria depois, em
        // loadAll(), já com a tela principal subindo.
        requireReadableContent(parsed.payload(), dek);

        PasswordStorage storage = new PasswordStorage(
                dir, dek, parsed.passwordSlot(), parsed.recoverySlot(), wrapKey, parsed.payload());
        if (!parsed.passwordSlot().params().isCurrent()) {
            // Migração de KDF (ex.: parâmetros do Argon2id ficaram mais
            // fortes): só o SLOT da senha muda, com salt novo — o conteúdo
            // cifrado com a dek nem precisa ser tocado.
            storage.rewrapPasswordSlot(masterPassword);
        }
        return storage;
    }

    /**
     * Abre o vault.dat atual com a dek já desembrulhada por outro meio — o
     * Windows Hello (ver HelloUnlock). Confere que essa dek abre ESTE cofre
     * (outro cofre, como um backup restaurado depois de ativar o Hello, tem
     * outra dek): se não abrir, WrongPasswordException. Sem cair para o
     * vault.bak e sem migrar KDF: isso fica para a senha mestre.
     */
    static PasswordStorage unlockWithDek(byte[] dekBytes)
            throws VaultCrypto.WrongPasswordException, VaultFileException {
        Path dir = defaultDirectory();
        byte[] fileBytes;
        try {
            fileBytes = Files.readAllBytes(dir.resolve("vault.dat"));
        } catch (IOException e) {
            throw new VaultFileException(VaultFileException.Reason.IO, String.valueOf(e.getMessage()), e);
        }
        if (!isV2(fileBytes)) {
            throw new VaultCrypto.WrongPasswordException();
        }
        VaultFileV2 parsed = parseV2(fileBytes);
        SecretKey dek = new SecretKeySpec(dekBytes, "AES");
        VaultCrypto.decrypt(parsed.payload(), dek); // dek de outro cofre: WrongPasswordException
        requireReadableContent(parsed.payload(), dek);
        return new PasswordStorage(dir, dek, parsed.passwordSlot(), parsed.recoverySlot(), null, parsed.payload());
    }

    /** Cópia da dek, só para HelloUnlock embrulhá-la (quem chama zera o array). */
    byte[] dekCopy() {
        return dek.getEncoded();
    }

    /*
     * Formato interno v3 (uma linha JSON por credencial, com identificador e
     * datas — ver PasswordEntry.toJsonLine). Abrir um cofre NÃO regrava nada:
     * linhas antigas (8 ou 10 campos com "|") são lidas com um identificador
     * determinístico (PasswordEntry.withStableIdFrom), igual em toda abertura,
     * e passam a v3 no primeiro salvamento. Gravar ao abrir seria perigoso —
     * ex.: um cofre aberto pelo vault.bak copiaria o vault.dat danificado por
     * cima da cópia boa.
     */
    /** true se alguma linha de credencial ainda está num formato anterior ao v3. */
    static boolean needsUpgrade(String content) {
        for (String line : content.split("\n")) {
            if (!line.isBlank() && !isMetaLine(line) && !PasswordEntry.isJsonLine(line)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Converte as linhas antigas em v3 (identificador novo, datas
     * desconhecidas = 0), mantendo na mesma ordem as linhas que já são v3 e
     * os metadados (resumo da verificação, registro de backup).
     */
    static String upgradeContent(String content) {
        List<String> out = new ArrayList<>();
        java.util.Map<String, Integer> seen = new java.util.HashMap<>();
        for (String line : content.split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            if (isMetaLine(line) || PasswordEntry.isJsonLine(line)) {
                out.add(line);
            } else {
                int occurrence = seen.merge(line, 1, Integer::sum);
                out.add(PasswordEntry.fromLine(line).withStableIdFrom(line, occurrence).toJsonLine());
            }
        }
        return String.join("\n", out);
    }

    /** Decifra e interpreta o conteúdo com uma dek JÁ validada; falha = arquivo danificado. */
    private static List<PasswordEntry> requireReadableContent(byte[] payload, SecretKey dek) throws VaultFileException {
        try {
            return parseEntries(VaultCrypto.decrypt(payload, dek));
        } catch (VaultCrypto.WrongPasswordException | RuntimeException e) {
            throw new VaultFileException(VaultFileException.Reason.CORRUPT,
                    "O conteúdo do cofre está danificado.", e);
        }
    }

    /**
     * Abre um cofre no formato v1 (ou mais antigo), confere a senha, e migra
     * pro v2: sorteia uma dek nova, recifra o conteúdo com ela, e a senha
     * mestre passa a embrulhar a dek em vez de cifrar o conteúdo direto.
     */
    private static PasswordStorage migrateLegacyToV2(Path dir, byte[] fileBytes, char[] masterPassword)
            throws VaultCrypto.WrongPasswordException, VaultFileException {
        LegacyVaultFile parsed = parseLegacy(fileBytes);
        SecretKey legacyContentKey = VaultCrypto.deriveKey(masterPassword, parsed.salt(), parsed.params());
        // Se a senha estiver errada, para aqui — antes de sortear qualquer
        // coisa nova ou tocar no disco.
        String content = VaultCrypto.decrypt(parsed.payload(), legacyContentKey);
        try {
            parseEntries(content);
            // Já sai em v3: uma gravação só (a versão anterior fica em vault.bak).
            content = upgradeContent(content);
        } catch (RuntimeException e) {
            throw new VaultFileException(VaultFileException.Reason.CORRUPT, "O conteúdo do cofre está danificado.", e);
        }

        SecretKey dek = VaultCrypto.randomContentKey();
        byte[] passwordSalt = VaultCrypto.randomBytes(VaultCrypto.SALT_LENGTH);
        VaultCrypto.KdfParams params = VaultCrypto.KdfParams.current();
        SecretKey wrapKey = VaultCrypto.deriveKey(masterPassword, passwordSalt, params);
        byte[] dekBytes = dek.getEncoded();
        byte[] wrappedDek = VaultCrypto.encryptBytes(dekBytes, wrapKey);
        Arrays.fill(dekBytes, (byte) 0);

        Slot passwordSlot = new Slot(params, passwordSalt, wrappedDek);
        byte[] payload = VaultCrypto.encrypt(content, dek);
        PasswordStorage migrated = new PasswordStorage(dir, dek, passwordSlot, null, wrapKey, payload);
        try {
            migrated.rewriteKeepingContent();
        } catch (IOException e) {
            // Sem gravar o v2, a dek nova sorteada aqui se perderia ao fechar
            // o app — melhor não abrir do que fingir que migrou.
            throw new VaultFileException(VaultFileException.Reason.IO, String.valueOf(e.getMessage()), e);
        }
        return migrated;
    }

    /**
     * Migração de KDF na abertura. É só um reforço: se a gravação falhar
     * (pasta só leitura, disco cheio), o cofre abre do mesmo jeito com o slot
     * antigo, e a migração é tentada de novo na próxima abertura.
     */
    private void rewrapPasswordSlot(char[] masterPassword) {
        byte[] newSalt = VaultCrypto.randomBytes(VaultCrypto.SALT_LENGTH);
        VaultCrypto.KdfParams target = VaultCrypto.KdfParams.current();
        SecretKey newWrapKey = VaultCrypto.deriveKey(masterPassword, newSalt, target);
        byte[] dekBytes = dek.getEncoded();
        byte[] wrappedDek = VaultCrypto.encryptBytes(dekBytes, newWrapKey);
        Arrays.fill(dekBytes, (byte) 0);
        Slot previousSlot = this.passwordSlot;
        SecretKey previousWrapKey = this.passwordWrapKey;
        this.passwordSlot = new Slot(target, newSalt, wrappedDek);
        this.passwordWrapKey = newWrapKey;
        try {
            rewriteKeepingContent();
        } catch (IOException e) {
            this.passwordSlot = previousSlot;
            this.passwordWrapKey = previousWrapKey;
            AppLog.plain("migração de KDF não gravada; cofre segue com o slot antigo", e);
        }
    }

    /**
     * Cria um cofre NOVO (primeira execução do app nesta máquina), protegido
     * pela senha mestre escolhida. Sorteia uma dek e um salt aleatórios e
     * grava um cofre vazio já em v2, sem frase de recuperação (ela é opcional
     * e configurada depois, se o usuário quiser — ver generateRecoveryPhrase).
     *
     * Se existir um arquivo passwords.txt do formato antigo (texto puro),
     * as credenciais dele são importadas para dentro do cofre criptografado
     * e o arquivo antigo é apagado — deixá-lo no disco anularia todo o ganho
     * de segurança da criptografia.
     *
     * Se o passwords.txt existir mas NÃO puder ser lido, nada é criado e ele
     * fica intacto (LegacyImportException): criar um cofre vazio e apagar o
     * arquivo seria perder em silêncio todas as credenciais antigas.
     */
    public static PasswordStorage createNew(char[] masterPassword) throws IOException, LegacyImportException {
        Path dir = defaultDirectory();
        PrivateFiles.createDirectory(dir);

        SecretKey dek = VaultCrypto.randomContentKey();
        byte[] passwordSalt = VaultCrypto.randomBytes(VaultCrypto.SALT_LENGTH);
        VaultCrypto.KdfParams params = VaultCrypto.KdfParams.current();
        SecretKey wrapKey = VaultCrypto.deriveKey(masterPassword, passwordSalt, params);
        byte[] dekBytes = dek.getEncoded();
        byte[] wrappedDek = VaultCrypto.encryptBytes(dekBytes, wrapKey);
        Arrays.fill(dekBytes, (byte) 0);
        Slot passwordSlot = new Slot(params, passwordSalt, wrappedDek);

        PasswordStorage storage = new PasswordStorage(
                dir, dek, passwordSlot, null, wrapKey, VaultCrypto.encrypt("", dek));
        List<PasswordEntry> legacy = storage.importLegacyEntries(); // lança ANTES de gravar qualquer coisa
        storage.saveAll(legacy);
        // Só apaga o texto puro depois que as credenciais estão gravadas no cofre.
        storage.deleteLegacyFile();
        return storage;
    }

    /**
     * Um arquivo de backup já conferido por inteiro (senha, cabeçalho,
     * conteúdo e cada credencial) e ainda NÃO aplicado — ver inspectBackup().
     * Guarda os bytes exatamente como foram conferidos, para que a
     * restauração grave isso e não uma releitura do arquivo (que pode ter
     * mudado entre a conferência e a confirmação).
     */
    public static final class BackupCheck {
        private final byte[] bytes;
        private final List<PasswordEntry> entries;

        private BackupCheck(byte[] bytes, List<PasswordEntry> entries) {
            this.bytes = bytes;
            this.entries = entries;
        }

        /** Quantas credenciais o backup tem — para a tela de confirmação. */
        public int entryCount() {
            return entries.size();
        }

        /**
         * As credenciais ativas do backup (sem a lixeira), já decifradas —
         * para JUNTAR a outro cofre em vez de substituí-lo (ver VaultMerge).
         */
        public List<PasswordEntry> entries() {
            return entries;
        }
    }

    /**
     * Confere um backup INTEIRO sem gravar nada: lê o arquivo, desembrulha a
     * dek (ou deriva a chave, num backup v1/antigo), decifra o conteúdo e
     * interpreta cada credencial. Só um backup que passa por tudo isso pode
     * ser restaurado.
     */
    public static BackupCheck inspectBackup(Path backupFile, char[] password)
            throws IOException, VaultCrypto.WrongPasswordException, VaultFileException {
        byte[] backupBytes = Files.readAllBytes(backupFile);
        return new BackupCheck(backupBytes, active(readAllEntries(backupBytes, password)));
    }

    /**
     * A chave de conteúdo (dek) de um arquivo de cofre, conferida com a
     * senha dele. Serve para o celular guardar, atrás da biometria, a chave
     * do cofre do computador e não pedir a senha nas próximas trocas por QR
     * (ver inspectBackupWithKey). Só cofres v2 têm dek; os antigos: null.
     * Quem chama zera o array.
     */
    public static byte[] contentKeyOf(Path backupFile, char[] password)
            throws IOException, VaultCrypto.WrongPasswordException, VaultFileException {
        byte[] fileBytes = Files.readAllBytes(backupFile);
        if (!isV2(fileBytes)) {
            return null;
        }
        VaultFileV2 parsed = parseV2(fileBytes);
        SecretKey wrapKey = VaultCrypto.deriveKey(password, parsed.passwordSlot().salt(), parsed.passwordSlot().params());
        return VaultCrypto.decryptBytes(parsed.passwordSlot().wrappedDek(), wrapKey);
    }

    /**
     * Igual a inspectBackup, mas abre com a dek em vez da senha. Uma dek que
     * não abre este arquivo (o cofre do outro lado foi trocado ou
     * restaurado) dá WrongPasswordException: aí volta a pedir a senha.
     */
    public static BackupCheck inspectBackupWithKey(Path backupFile, byte[] dekBytes)
            throws IOException, VaultCrypto.WrongPasswordException, VaultFileException {
        byte[] fileBytes = Files.readAllBytes(backupFile);
        if (!isV2(fileBytes)) {
            throw new VaultCrypto.WrongPasswordException();
        }
        VaultFileV2 parsed = parseV2(fileBytes);
        SecretKey dek = new SecretKeySpec(dekBytes, "AES");
        VaultCrypto.decrypt(parsed.payload(), dek); // dek de outro cofre: WrongPasswordException
        return new BackupCheck(fileBytes, active(requireReadableContent(parsed.payload(), dek)));
    }

    /** Atalho: inspectBackup() + restoreFromBackup(BackupCheck, ...). */
    public static PasswordStorage restoreFromBackup(Path backupFile, char[] password)
            throws IOException, VaultCrypto.WrongPasswordException, VaultFileException {
        return restoreFromBackup(inspectBackup(backupFile, password), password);
    }

    /**
     * Restaura o cofre a partir de um backup JÁ CONFERIDO por inspectBackup(),
     * substituindo o vault.dat atual pelo conteúdo do backup.
     *
     * A senha é conferida contra o PRÓPRIO ARQUIVO DE BACKUP — o backup pode
     * ter sido feito com um salt diferente do cofre atual (todo backup carrega
     * o seu próprio), então não dá para reaproveitar a chave já derivada da
     * sessão em curso. O backup pode até estar num formato mais antigo (v1)
     * do que o cofre atual (v2).
     *
     * O vault.dat atual (se existir) é preservado em vault.pre-restore.bak
     * ANTES de ser substituído — um nome próprio, diferente do vault.bak que
     * unlock() já usa para outra finalidade (recuperar de uma gravação
     * incompleta). Reaproveitar vault.bak aqui faria a migração de formato,
     * que acontece no fim deste método, sobrescrever essa cópia de segurança
     * com o próprio backup recém-restaurado — perdendo exatamente o estado que
     * essa cópia deveria proteger.
     *
     * A gravação é feita num temporário e movida por cima do vault.dat (nunca
     * fica um cofre pela metade). Se qualquer passo depois disso falhar, o
     * vault.dat anterior volta a partir do vault.pre-restore.bak.
     *
     * Termina abrindo os bytes restaurados, o que já migra o arquivo para o
     * formato/algoritmo atual se o backup for antigo.
     */
    public static PasswordStorage restoreFromBackup(BackupCheck checked, char[] password)
            throws IOException, VaultCrypto.WrongPasswordException, VaultFileException {
        Path dir = defaultDirectory();
        PrivateFiles.createDirectory(dir);
        Path vaultFile = dir.resolve("vault.dat");
        Path preRestoreSnapshot = dir.resolve("vault.pre-restore.bak");

        boolean hadVault = Files.exists(vaultFile);
        if (hadVault) {
            // Só os bytes (sem atributos como "somente leitura" — ver writeRaw).
            Files.write(preRestoreSnapshot, Files.readAllBytes(vaultFile));
        }
        try {
            replaceAtomically(vaultFile, checked.bytes);
            return openAndMigrate(dir, checked.bytes, password);
        } catch (IOException | VaultCrypto.WrongPasswordException | VaultFileException | RuntimeException failure) {
            try {
                if (hadVault) {
                    replaceAtomically(vaultFile, Files.readAllBytes(preRestoreSnapshot));
                } else {
                    Files.deleteIfExists(vaultFile);
                }
            } catch (IOException rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }
            throw failure;
        }
    }

    /**
     * Lê TODAS as credenciais de um arquivo de cofre (v2, v1 ou o mais
     * antigo) com a senha mestre, sem tocar no disco nem migrar nada.
     */
    private static List<PasswordEntry> readAllEntries(byte[] fileBytes, char[] password)
            throws VaultCrypto.WrongPasswordException, VaultFileException {
        if (isV2(fileBytes)) {
            VaultFileV2 parsed = parseV2(fileBytes);
            SecretKey wrapKey = VaultCrypto.deriveKey(password, parsed.passwordSlot().salt(), parsed.passwordSlot().params());
            byte[] dekBytes = VaultCrypto.decryptBytes(parsed.passwordSlot().wrappedDek(), wrapKey);
            SecretKey dek = new SecretKeySpec(dekBytes, "AES");
            Arrays.fill(dekBytes, (byte) 0);
            return requireReadableContent(parsed.payload(), dek);
        }
        LegacyVaultFile parsed = parseLegacy(fileBytes);
        SecretKey key = VaultCrypto.deriveKey(password, parsed.salt(), parsed.params());
        // Num arquivo antigo a senha cifra o conteúdo direto: aqui falha de
        // tag = senha errada (não há como separar de "arquivo danificado").
        String content = VaultCrypto.decrypt(parsed.payload(), key);
        try {
            return parseEntries(content);
        } catch (RuntimeException e) {
            throw new VaultFileException(VaultFileException.Reason.CORRUPT, "O conteúdo do cofre está danificado.", e);
        }
    }

    /** Grava num temporário ao lado e move por cima do destino (atômico quando o sistema permite). */
    private static void replaceAtomically(Path target, byte[] bytes) throws IOException {
        Path temporaryFile = target.resolveSibling(target.getFileName() + ".tmp");
        try {
            Files.write(temporaryFile, bytes);
            try {
                Files.move(temporaryFile, target,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporaryFile, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(temporaryFile);
            } catch (IOException ignored) {
                // A leftover temporary file is never treated as the vault.
            }
        }
    }

    /**
     * Confere se a senha digitada é a mesma que abriu este cofre.
     *
     * Usado pelas confirmações dentro do app ("Ver senha", "Copiar senha").
     * Antes existia um arquivo master.key com um hash da senha só para isso;
     * ele foi removido porque era um segundo alvo para ataque offline, e
     * porque a comparação abaixo dá a mesma garantia sem guardar nada a mais.
     *
     * MessageDigest.isEqual compara os bytes sempre no mesmo tempo, não
     * importa onde eles diferem — evita um ataque que tenta adivinhar a chave
     * medindo quanto tempo a comparação demora.
     */
    public boolean matchesPassword(char[] candidate) {
        SecretKey derived = VaultCrypto.deriveKey(candidate, passwordSlot.salt(), passwordSlot.params());
        if (passwordWrapKey == null) {
            // Cofre aberto pelo Windows Hello (unlockWithDek): não há chave da
            // senha em memória para comparar. Confere desembrulhando a dek pelo
            // slot da senha — e, se abrir, guarda a chave para as próximas vezes.
            try {
                byte[] dekBytes = VaultCrypto.decryptBytes(passwordSlot.wrappedDek(), derived);
                Arrays.fill(dekBytes, (byte) 0);
                passwordWrapKey = derived;
                return true;
            } catch (VaultCrypto.WrongPasswordException e) {
                return false;
            }
        }
        // getEncoded() devolve uma CÓPIA NOVA a cada chamada. Sem zerar, cada
        // confirmação de senha deixava duas cópias da chave AES soltas no heap.
        byte[] esperada = passwordWrapKey.getEncoded();
        byte[] digitada = derived.getEncoded();
        try {
            return MessageDigest.isEqual(esperada, digitada);
        } finally {
            Arrays.fill(esperada, (byte) 0);
            Arrays.fill(digitada, (byte) 0);
            // O objeto `derived` em si não dá para apagar: SecretKeySpec não
            // implementa destroy() (lança DestroyFailedException). Ele fica
            // para o coletor de lixo.
        }
    }

    /**
     * Troca a senha mestre: confere a atual e reembrulha a MESMA dek com a
     * nova (salt novo, KDF atual). O conteúdo cifrado e o slot da frase de
     * recuperação não mudam — a frase continua abrindo o cofre.
     *
     * O vault.bak é invalidado pelo mesmo motivo de finishWithNewMasterPassword:
     * a senha antiga não pode continuar abrindo o backup interno (unlock()
     * tenta o vault.bak quando o vault.dat não abre). Backups EXTERNOS (.rvkv)
     * já exportados não são tocados e continuam abrindo com a senha antiga —
     * cabe à tela avisar isso.
     *
     * Não guarda nem zera os arrays recebidos: quem chama é dono deles.
     *
     * @throws VaultCrypto.WrongPasswordException a senha atual não confere (nada muda)
     * @throws IOException a primeira gravação falhou (nada muda, nem em memória)
     */
    public synchronized void changeMasterPassword(char[] currentPassword, char[] newPassword)
            throws VaultCrypto.WrongPasswordException, IOException {
        if (!matchesPassword(currentPassword)) {
            throw new VaultCrypto.WrongPasswordException();
        }
        byte[] newSalt = VaultCrypto.randomBytes(VaultCrypto.SALT_LENGTH);
        VaultCrypto.KdfParams params = VaultCrypto.KdfParams.current();
        SecretKey newWrapKey = VaultCrypto.deriveKey(newPassword, newSalt, params);
        byte[] dekBytes = dek.getEncoded();
        byte[] wrappedDek = VaultCrypto.encryptBytes(dekBytes, newWrapKey);
        Arrays.fill(dekBytes, (byte) 0);

        Slot previousSlot = this.passwordSlot;
        SecretKey previousWrapKey = this.passwordWrapKey;
        this.passwordSlot = new Slot(params, newSalt, wrappedDek);
        this.passwordWrapKey = newWrapKey;
        try {
            rewriteKeepingContent();
        } catch (IOException e) {
            this.passwordSlot = previousSlot;
            this.passwordWrapKey = previousWrapKey;
            throw e;
        }
        // Daqui em diante o vault.dat já está com a senha nova (e a memória
        // também). A segunda gravação só serve para tirar a senha antiga do
        // vault.bak; se ela falhar, apagar o vault.bak dá o mesmo resultado.
        try {
            rewriteKeepingContent();
        } catch (IOException e) {
            AppLog.plain("troca de senha: vault.bak não regravado; apagando para a senha antiga não abrir", e);
            try {
                Files.deleteIfExists(backupVaultFile);
            } catch (IOException deleteFailure) {
                AppLog.plain("troca de senha: vault.bak antigo não pôde ser apagado", deleteFailure);
            }
        }
    }

    // ------------------------------------------------------------------
    // Frase de recuperação
    // ------------------------------------------------------------------

    /**
     * Gera uma frase de recuperação NOVA para este cofre (substitui uma
     * anterior, se existir) e grava o cofre já com o slot novo. Devolve as
     * palavras — a ÚNICA vez que elas existem em algum lugar: nem o app nem o
     * arquivo do cofre guardam a frase em si, só o resultado de embrulhar a
     * dek com ela. Quem chamar é responsável por mostrar/imprimir a frase e
     * não guardar essa lista em nenhum outro lugar (log, clipboard longo, etc).
     */
    public synchronized List<String> generateRecoveryPhrase() {
        List<String> words = RecoveryPhrase.generate();
        char[] normalized = RecoveryPhrase.normalize(words);
        try {
            byte[] salt = VaultCrypto.randomBytes(VaultCrypto.SALT_LENGTH);
            VaultCrypto.KdfParams params = VaultCrypto.KdfParams.current();
            SecretKey wrapKey = VaultCrypto.deriveKey(normalized, salt, params);
            byte[] dekBytes = dek.getEncoded();
            byte[] wrappedDek = VaultCrypto.encryptBytes(dekBytes, wrapKey);
            Arrays.fill(dekBytes, (byte) 0);
            Slot previous = this.recoverySlot;
            this.recoverySlot = new Slot(params, salt, wrappedDek);
            try {
                rewriteKeepingContent();
            } catch (IOException e) {
                // Não gravou: a frase nova não pode valer nem em memória.
                this.recoverySlot = previous;
                throw new UncheckedIOException(e);
            }
            return words;
        } finally {
            Arrays.fill(normalized, '\0');
        }
    }

    /** Desativa a frase de recuperação configurada (se existir). */
    public synchronized void removeRecoveryPhrase() {
        if (this.recoverySlot != null) {
            Slot previous = this.recoverySlot;
            this.recoverySlot = null;
            try {
                rewriteKeepingContentInvalidatingBackup();
            } catch (IOException e) {
                this.recoverySlot = previous;
                throw new UncheckedIOException(e);
            }
        }
    }

    /**
     * Tenta destravar o cofre pela FRASE DE RECUPERAÇÃO em vez da senha
     * mestre. Se der certo, devolve um {@link RecoveredVault}: o conteúdo já
     * está acessível (nada foi perdido), mas falta escolher uma senha mestre
     * nova antes de o cofre voltar a funcionar normalmente — ver
     * {@link RecoveredVault#finishWithNewMasterPassword}.
     */
    public static RecoveredVault unlockWithRecoveryPhrase(List<String> words)
            throws VaultCrypto.WrongPasswordException, VaultFileException {
        Path dir = defaultDirectory();
        byte[] fileBytes;
        try {
            fileBytes = Files.readAllBytes(dir.resolve("vault.dat"));
        } catch (IOException e) {
            throw new VaultFileException(VaultFileException.Reason.IO, String.valueOf(e.getMessage()), e);
        }
        // Um cofre v1/antigo nunca tem frase de recuperação: ela só existe a
        // partir do momento em que o cofre já migrou pro v2 (o que acontece
        // sozinho no primeiro desbloqueio normal com a senha mestre).
        if (!isV2(fileBytes)) {
            throw new VaultCrypto.WrongPasswordException();
        }
        VaultFileV2 parsed = parseV2(fileBytes);
        if (parsed.recoverySlot() == null) {
            throw new VaultCrypto.WrongPasswordException();
        }
        char[] normalized = RecoveryPhrase.normalize(words);
        try {
            SecretKey wrapKey = VaultCrypto.deriveKey(normalized, parsed.recoverySlot().salt(), parsed.recoverySlot().params());
            byte[] dekBytes = VaultCrypto.decryptBytes(parsed.recoverySlot().wrappedDek(), wrapKey);
            SecretKey dek = new SecretKeySpec(dekBytes, "AES");
            Arrays.fill(dekBytes, (byte) 0);
            requireReadableContent(parsed.payload(), dek); // peekEntries() não pode estourar depois
            return new RecoveredVault(dir, dek, parsed.recoverySlot(), parsed.payload());
        } finally {
            Arrays.fill(normalized, '\0');
        }
    }

    /**
     * Cofre destravado pela frase de recuperação, à espera de uma senha
     * mestre nova. De propósito não expõe saveAll()/edição — só dá pra ver
     * quantas credenciais existem (pra tranquilizar quem está recuperando) e
     * concluir a recuperação escolhendo a senha nova.
     */
    public static final class RecoveredVault {
        private final Path dir;
        private final SecretKey dek;
        private final Slot recoverySlot;
        private final byte[] payload;

        private RecoveredVault(Path dir, SecretKey dek, Slot recoverySlot, byte[] payload) {
            this.dir = dir;
            this.dek = dek;
            this.recoverySlot = recoverySlot;
            this.payload = payload;
        }

        /** As credenciais já recuperadas — só para mostrar "recuperamos N credenciais" na tela. */
        public List<PasswordEntry> peekEntries() {
            try {
                return active(parseEntries(VaultCrypto.decrypt(payload, dek)));
            } catch (VaultCrypto.WrongPasswordException e) {
                // Não deveria acontecer: a dek já foi validada em unlockWithRecoveryPhrase.
                throw new IllegalStateException(e.getMessage(), e);
            }
        }

        /**
         * Confirma a recuperação: embrulha a MESMA dek com a senha mestre
         * nova (a frase de recuperação continua valendo, para o caso de
         * esquecer de novo) e grava o cofre já pronto pra uso normal.
         *
         * Duas gravações, como em rewriteKeepingContentInvalidatingBackup:
         *  - a 1ª põe a senha nova no vault.dat. Se ELA falha, lança
         *    IOException e nada mudou no disco — o cofre continua abrindo
         *    com a frase, e dá para tentar de novo (este objeto continua
         *    valendo);
         *  - a 2ª só renova o vault.bak. Se só ela falha, a senha nova JÁ
         *    vale: devolve o cofre normalmente e registra no log. O vault.bak
         *    antigo abre só com a senha esquecida ou a frase, e o próximo
         *    salvamento o renova de qualquer jeito.
         *
         * @throws IOException a senha nova não foi gravada (nada mudou)
         */
        public PasswordStorage finishWithNewMasterPassword(char[] newMasterPassword) throws IOException {
            byte[] salt = VaultCrypto.randomBytes(VaultCrypto.SALT_LENGTH);
            VaultCrypto.KdfParams params = VaultCrypto.KdfParams.current();
            SecretKey wrapKey = VaultCrypto.deriveKey(newMasterPassword, salt, params);
            byte[] dekBytes = dek.getEncoded();
            byte[] wrappedDek = VaultCrypto.encryptBytes(dekBytes, wrapKey);
            Arrays.fill(dekBytes, (byte) 0);
            Slot passwordSlot = new Slot(params, salt, wrappedDek);
            PasswordStorage storage = new PasswordStorage(dir, dek, passwordSlot, recoverySlot, wrapKey, payload);
            storage.rewriteKeepingContent(); // falhou aqui: nada mudou no disco
            try {
                storage.rewriteKeepingContent(); // renova o vault.bak
            } catch (IOException e) {
                AppLog.plain("senha mestre nova gravada, mas o vault.bak não foi renovado", e);
            }
            return storage;
        }
    }

    // ------------------------------------------------------------------
    // Leitura e gravação das credenciais
    // ------------------------------------------------------------------

    /**
     * Lê o cofre (já em memória, descriptografado sob demanda) e devolve as
     * credenciais ATIVAS — as da lixeira ficam de fora (ver loadTrash).
     */
    public List<PasswordEntry> loadAll() {
        return active(parseEntries(currentContent()));
    }

    /**
     * As credenciais na lixeira, a excluída mais recentemente primeiro. As que
     * já passaram dos 30 dias não aparecem (e saem do arquivo no próximo
     * salvamento — abrir o cofre não grava nada).
     */
    public List<PasswordEntry> loadTrash() {
        long now = clock.getAsLong();
        return parseEntries(currentContent()).stream()
                .filter(e -> e.isTrashed() && !e.trashExpired(now))
                .sorted(java.util.Comparator.comparingLong(PasswordEntry::getDeletedAt).reversed())
                .toList();
    }

    /** Relógio da lixeira (prazo de 30 dias); os testes trocam. */
    static java.util.function.LongSupplier clock = System::currentTimeMillis;

    private static List<PasswordEntry> active(List<PasswordEntry> all) {
        return all.stream().filter(e -> !e.isTrashed()).toList();
    }

    /**
     * Uma credencial por linha. Quebras de linha que façam parte do conteúdo
     * já foram "escapadas" pelo PasswordEntry.toLine(), então aqui todo "\n"
     * de verdade é mesmo o fim de uma credencial.
     */
    private static List<PasswordEntry> parseEntries(String content) {
        List<PasswordEntry> entries = new ArrayList<>();
        java.util.Map<String, Integer> seen = new java.util.HashMap<>();
        for (String line : content.split("\n")) {
            if (!line.isBlank() && !isMetaLine(line)) {
                // v3 (JSON) ou formato antigo de 8/10 campos — os dois são lidos;
                // o antigo ganha um identificador determinístico (sem gravar nada).
                if (PasswordEntry.isJsonLine(line)) {
                    entries.add(PasswordEntry.fromJsonLine(line));
                } else {
                    int occurrence = seen.merge(line, 1, Integer::sum);
                    entries.add(PasswordEntry.fromLine(line).withStableIdFrom(line, occurrence));
                }
            }
        }
        return entries;
    }

    /**
     * Linhas de METADADOS (começam com "\@" — ver LeakCheckSummary) moram no
     * mesmo conteúdo cifrado das credenciais, mas não são credenciais. Hoje só
     * existe o resumo da verificação de vazamentos. Um cofre sem nenhuma
     * dessas linhas (todos os anteriores) é lido e regravado como sempre foi.
     *
     * Limite conhecido: um app de versão ANTERIOR a esta não conhece a linha
     * e trataria o conteúdo como danificado. Só acontece se alguém voltar
     * para uma versão antiga depois de rodar uma verificação completa.
     */
    private static boolean isMetaLine(String line) {
        return line.startsWith(LeakCheckSummary.META_PREFIX);
    }

    /** As linhas de metadados do conteúdo, na ordem em que estão. */
    private static List<String> metaLines(String content) {
        List<String> meta = new ArrayList<>();
        for (String line : content.split("\n")) {
            if (isMetaLine(line)) {
                meta.add(line);
            }
        }
        return meta;
    }

    /** Conteúdo decifrado do que está em memória (= o que está no disco). */
    private String currentContent() {
        try {
            return VaultCrypto.decrypt(encryptedPayload, dek);
        } catch (VaultCrypto.WrongPasswordException e) {
            throw new IllegalStateException(e.getMessage(), e); // ver loadAll()
        }
    }

    private static String joinContent(List<String> entryLines, List<String> metaLines) {
        List<String> all = new ArrayList<>(entryLines);
        all.addAll(metaLines);
        return String.join("\n", all);
    }

    /** Resumo da última verificação de vazamentos completa, se houver uma gravada neste cofre. */
    public Optional<LeakCheckSummary> leakCheckSummary() {
        for (String line : metaLines(currentContent())) {
            Optional<LeakCheckSummary> found = LeakCheckSummary.fromLine(line);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    /**
     * Grava (substituindo o anterior) o resumo da verificação de vazamentos.
     * As linhas das credenciais são regravadas exatamente como estavam;
     * metadados de outro tipo também. Mesma garantia do saveAll(): se a
     * gravação falhar, nem o arquivo nem a memória mudam.
     */
    public synchronized void saveLeakCheckSummary(LeakCheckSummary summary) throws IOException {
        List<String> entryLines = new ArrayList<>();
        List<String> meta = new ArrayList<>();
        for (String line : currentContent().split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            if (!isMetaLine(line)) {
                entryLines.add(line);
            } else if (!line.startsWith(LeakCheckSummary.LINE_PREFIX)) {
                meta.add(line); // metadado de outro tipo: fica como está
            }
        }
        meta.add(summary.toLine());
        writeContent(joinContent(entryLines, meta));
    }

    // ------------------------------------------------------------------
    // Extensões de navegador pareadas (ver BrowserPairing)
    // ------------------------------------------------------------------

    /** As extensões pareadas com este cofre, na ordem gravada. Linhas estragadas são ignoradas. */
    public List<BrowserPairing> browserPairings() {
        List<BrowserPairing> out = new ArrayList<>();
        for (String line : metaLines(currentContent())) {
            BrowserPairing.fromLine(line).ifPresent(out::add);
        }
        return out;
    }

    /**
     * Grava a lista de pareamentos, substituindo a anterior por inteiro
     * (lista vazia = nenhuma extensão pareada). Credenciais e outros
     * metadados ficam como estão. Se a gravação falhar, nada muda.
     */
    public synchronized void saveBrowserPairings(List<BrowserPairing> pairings) throws IOException {
        if (pairings.size() > BrowserPairing.MAX_PAIRINGS) {
            throw new IllegalArgumentException("pareamentos demais");
        }
        List<String> entryLines = new ArrayList<>();
        List<String> meta = new ArrayList<>();
        for (String line : currentContent().split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            if (!isMetaLine(line)) {
                entryLines.add(line);
            } else if (!line.startsWith(BrowserPairing.LINE_PREFIX)) {
                meta.add(line);
            }
        }
        pairings.forEach(p -> meta.add(p.toLine()));
        writeContent(joinContent(entryLines, meta));
    }

    // ------------------------------------------------------------------
    // Backup com registro (ver BackupRecord)
    // ------------------------------------------------------------------

    /**
     * true se o vault.dat desta máquina tem uma frase de recuperação
     * configurada. Lê só o cabeçalho (que não é secreto: diz quais slots
     * existem, não o que há neles), então funciona ANTES do desbloqueio —
     * serve para a tela de "Esqueci a senha mestre" indicar a recuperação em
     * vez do reset. Qualquer problema de leitura = false.
     */
    public static boolean vaultFileHasRecoveryPhrase() {
        try {
            byte[] head = new byte[MAGIC.length + 2];
            try (java.io.InputStream in = Files.newInputStream(defaultDirectory().resolve("vault.dat"))) {
                if (in.readNBytes(head, 0, head.length) < head.length) {
                    return false;
                }
            }
            return isV2(head) && head[MAGIC.length + 1] != 0;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Registro do último backup criado deste cofre, se houver um. */
    public Optional<BackupRecord> backupRecord() {
        for (String line : metaLines(currentContent())) {
            Optional<BackupRecord> found = BackupRecord.fromLine(line);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    /** true se as credenciais de agora diferem das que estavam no backup registrado. */
    public boolean changedSince(BackupRecord record) {
        return !BackupRecord.hashOf(entryLines(currentContent())).equals(record.contentHash());
    }

    private static List<String> entryLines(String content) {
        List<String> lines = new ArrayList<>();
        for (String line : content.split("\n")) {
            if (!line.isBlank() && !isMetaLine(line)) {
                lines.add(line);
            }
        }
        return lines;
    }

    /**
     * O cofre inteiro como um arquivo .rvkv em MEMÓRIA, cifrado como um
     * backup (mesma dek, mesmas fatias de senha/frase) — para levar a outro
     * aparelho por QR (QrTransfer). Não grava nada e não conta como backup:
     * o registro de backups e o lembrete dos 30 dias não mudam.
     */
    public synchronized byte[] transferBytes() {
        List<String> lines = new ArrayList<>();
        List<String> meta = new ArrayList<>();
        for (String line : currentContent().split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            if (!isMetaLine(line)) {
                lines.add(line);
            } else if (!line.startsWith(BackupRecord.LINE_PREFIX)) {
                meta.add(line);
            }
        }
        return buildV2(VaultCrypto.encrypt(joinContent(lines, meta), dek));
    }

    /**
     * Backup do cofre gravado sem passar por texto puro, já com o registro
     * deste backup dentro dele (assim um cofre restaurado deste arquivo sabe
     * de qual backup veio).
     *
     * Ordem, para nunca marcar como feito o que não foi:
     *   1. monta o conteúdo novo (credenciais + metadados + registro) e cifra;
     *   2. grava no DESTINO (temporário + move) e lê de volta para conferir
     *      que o arquivo no disco é byte a byte o que foi gerado;
     *   3. só então grava o mesmo conteúdo no vault.dat.
     * Falha em 1 ou 2: IOException e nada muda (nem o cofre, nem a memória).
     * Falha em 3: o arquivo de backup existe e está conferido, mas o cofre não
     * guardou o registro — BackupNotRecordedException; o estado continua o
     * de antes (conservador: não diz que está em dia).
     */
    public synchronized BackupRecord createBackup(Path destination, long now) throws IOException {
        List<String> lines = new ArrayList<>();
        List<String> meta = new ArrayList<>();
        for (String line : currentContent().split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            if (!isMetaLine(line)) {
                lines.add(line);
            } else if (!line.startsWith(BackupRecord.LINE_PREFIX)) {
                meta.add(line); // outros metadados (ex.: verificação) seguem junto
            }
        }
        BackupRecord record = new BackupRecord(now, destination.getFileName().toString(), BackupRecord.hashOf(lines));
        meta.add(record.toLine());
        byte[] payload = VaultCrypto.encrypt(joinContent(lines, meta), dek);
        byte[] fileBytes = buildV2(payload);

        Path temporary = destination.resolveSibling(destination.getFileName() + ".tmp");
        try {
            Files.write(temporary, fileBytes);
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        if (!Arrays.equals(Files.readAllBytes(destination), fileBytes)) {
            throw new BackupVerificationException();
        }
        try {
            writeRaw(payload);
        } catch (IOException e) {
            throw new BackupNotRecordedException(record, e);
        }
        return record;
    }

    /** A leitura de volta do arquivo de backup não confere com o que foi gerado. */
    public static final class BackupVerificationException extends IOException {
        BackupVerificationException() {
            super("O arquivo gravado não confere com o backup gerado.");
        }
    }

    /** O backup foi gravado e conferido, mas o registro não entrou no cofre. */
    public static final class BackupNotRecordedException extends IOException {
        private final transient BackupRecord record;

        BackupNotRecordedException(BackupRecord record, IOException cause) {
            super("Backup criado, mas o registro não foi gravado no cofre.", cause);
            this.record = record;
        }

        public BackupRecord record() {
            return record;
        }
    }

    /**
     * Criptografa a lista inteira e sobrescreve o arquivo.
     *
     * Reescrever tudo (em vez de tentar atualizar uma linha específica) é bem
     * mais simples e, com dezenas ou centenas de credenciais, não faz
     * diferença de desempenho. Com criptografia isso é ainda mais verdade:
     * o conteúdo é embaralhado como um bloco único, então não existe a opção
     * de "editar só um pedaço" do arquivo.
     *
     * Se a gravação falhar (IOException), NADA muda: nem o arquivo, nem o que
     * este objeto tem em memória — loadAll() continua devolvendo o estado
     * anterior. Quem chama decide o que fazer com a lista que tentou gravar.
     */
    public synchronized void saveAll(List<PasswordEntry> entries) throws IOException {
        // A lixeira atual segue junto (menos o que voltou para a lista ativa).
        java.util.Set<String> activeIds = new java.util.HashSet<>();
        entries.forEach(e -> activeIds.add(e.getId()));
        saveAll(entries, loadTrash().stream().filter(t -> !activeIds.contains(t.getId())).toList());
    }

    /**
     * Grava as credenciais ativas E a lixeira. Itens da lixeira que já
     * passaram dos 30 dias são descartados aqui (nunca na abertura).
     */
    public synchronized void saveAll(List<PasswordEntry> entries, List<PasswordEntry> trash) throws IOException {
        long now = clock.getAsLong();
        List<PasswordEntry> all = new ArrayList<>(entries);
        for (PasswordEntry t : trash) {
            if (!t.isTrashed()) {
                throw new IllegalArgumentException("item da lixeira sem data de exclusão");
            }
            if (!t.trashExpired(now)) {
                all.add(t);
            }
        }
        // Os metadados (ex.: resumo da verificação) seguem junto: salvar uma
        // credencial não pode apagar o resultado da última verificação.
        // Sempre grava em v3. O app sempre dá identificador às credenciais que
        // cria (PasswordEntry.asNew); um objeto ainda sem identificador ganha
        // um determinístico pelo conteúdo — o mesmo a cada salvamento.
        java.util.Map<String, Integer> seen = new java.util.HashMap<>();
        List<String> lines = new ArrayList<>();
        for (PasswordEntry e : all) {
            String legacy = e.toLine();
            lines.add(e.withStableIdFrom(legacy, seen.merge(legacy, 1, Integer::sum)).toJsonLine());
        }
        writeContent(joinContent(lines, metaLines(currentContent())));
    }

    /** Cifra um conteúdo novo com a dek e grava. Usado por saveAll(). */
    private void writeContent(String content) throws IOException {
        writeRaw(VaultCrypto.encrypt(content, dek));
    }

    /**
     * Regrava o arquivo reaproveitando o conteúdo cifrado JÁ EXISTENTE (a dek
     * não muda) — usado quando só um SLOT muda: migração de KDF, gerar/tirar
     * a frase de recuperação, ou concluir uma recuperação com senha nova. O
     * conteúdo em si não precisa ser descriptografado nem recifrado nesses
     * casos.
     */
    private void rewriteKeepingContent() throws IOException {
        writeRaw(this.encryptedPayload);
    }

    /**
     * Igual a rewriteKeepingContent(), mas gravando DUAS vezes seguidas.
     *
     * writeRaw() sempre copia o vault.dat de ANTES da gravação para o
     * vault.bak (proteção contra queda de energia no meio da escrita — ver
     * writeRaw). Isso é o certo pra um save comum, mas tem um efeito
     * colateral quando o que muda é justamente QUEM consegue abrir o cofre
     * (senha mestre nova depois de uma recuperação, ou remoção da frase de
     * recuperação): o vault.bak ficaria, por uma gravação, com a credencial
     * ANTIGA ainda funcionando — porque unlock() tenta o vault.bak quando o
     * vault.dat principal não abre. A segunda gravação faz o vault.bak virar
     * cópia do MESMO conteúdo já novo, fechando essa janela: a credencial
     * revogada para de funcionar imediatamente, nos dois arquivos.
     */
    private void rewriteKeepingContentInvalidatingBackup() throws IOException {
        rewriteKeepingContent();
        rewriteKeepingContent();
    }

    /**
     * Grava um payload já cifrado (com a dek) no formato v2 atual.
     *
     * A gravação é feita num arquivo temporário e só depois movida por cima do
     * cofre, com uma cópia do anterior em vault.bak. Assim, uma queda de energia
     * no meio da escrita nunca deixa o cofre pela metade.
     *
     * O payload em memória só passa a ser o novo DEPOIS que o move deu certo:
     * se qualquer passo falhar, o objeto continua igual ao arquivo em disco.
     */
    private void writeRaw(byte[] payload) throws IOException {
        byte[] fileBytes = buildV2(payload);

        Path temporaryFile = vaultFile.resolveSibling("vault.dat.tmp");
        try {
            Files.write(temporaryFile, fileBytes);
            if (Files.exists(vaultFile)) {
                // Copia só os BYTES: Files.copy levaria junto atributos do
                // vault.dat (no Windows, "somente leitura"), e um vault.bak
                // somente leitura travaria todos os saves seguintes mesmo
                // depois de o vault.dat ser liberado.
                Files.write(backupVaultFile, Files.readAllBytes(vaultFile));
            }
            try {
                Files.move(temporaryFile, vaultFile,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporaryFile, vaultFile, StandardCopyOption.REPLACE_EXISTING);
            }
            this.encryptedPayload = payload;
        } finally {
            try {
                Files.deleteIfExists(temporaryFile);
            } catch (IOException ignored) {
                // A leftover temporary file is never treated as the vault.
            }
        }
    }

    /**
     * Lê o antigo passwords.txt em texto puro, se existir, para não perder
     * dados de quem já usava a versão anterior do app.
     *
     * Se ele existir mas não puder ser lido (permissão, encoding, linha fora
     * do formato), lança LegacyImportException em vez de devolver uma lista
     * vazia: o chamador (createNew) apagaria o arquivo logo depois.
     */
    private List<PasswordEntry> importLegacyEntries() throws LegacyImportException {
        List<PasswordEntry> entries = new ArrayList<>();
        if (!Files.exists(legacyPlainTextFile)) {
            return entries;
        }
        try {
            for (String line : Files.readAllLines(legacyPlainTextFile, StandardCharsets.UTF_8)) {
                if (!line.isBlank()) {
                    entries.add(PasswordEntry.fromLine(line));
                }
            }
        } catch (IOException | RuntimeException e) {
            throw new LegacyImportException(legacyPlainTextFile, e);
        }
        return entries;
    }

    /** Apaga o arquivo de texto puro após a migração. */
    private void deleteLegacyFile() {
        try {
            Files.deleteIfExists(legacyPlainTextFile);
        } catch (IOException ignored) {
            // Se não der para apagar (arquivo aberto em outro programa, por
            // exemplo), não é motivo para impedir o app de funcionar.
        }
    }
}
