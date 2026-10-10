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

    /** Pasta onde ficam os arquivos do app, dentro da pasta do usuário. */
    public static Path defaultDirectory() {
        return Path.of(System.getProperty("user.home"), "password-manager");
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
    private static LegacyVaultFile parseLegacy(byte[] fileBytes) {
        boolean temCabecalho = fileBytes.length >= HEADER_LENGTH_V1 + VaultCrypto.SALT_LENGTH
                && Arrays.equals(Arrays.copyOfRange(fileBytes, 0, MAGIC.length), MAGIC);

        if (!temCabecalho) {
            byte[] salt = Arrays.copyOfRange(fileBytes, 0, VaultCrypto.SALT_LENGTH);
            byte[] payload = Arrays.copyOfRange(fileBytes, VaultCrypto.SALT_LENGTH, fileBytes.length);
            return new LegacyVaultFile(VaultCrypto.KdfParams.legacyPbkdf2(), salt, payload);
        }

        byte version = fileBytes[MAGIC.length];
        if (version != FORMAT_VERSION_V1) {
            throw new IllegalStateException(
                    "Cofre gravado por uma versão mais nova do app (formato " + version + ").");
        }
        ByteBuffer buffer = ByteBuffer.wrap(fileBytes, MAGIC.length + 1, HEADER_LENGTH_V1 - MAGIC.length - 1);
        int algorithmId = buffer.get() & 0xFF;
        int p1 = buffer.getInt();
        int p2 = buffer.getInt();
        int p3 = buffer.getInt();

        byte[] salt = Arrays.copyOfRange(fileBytes, HEADER_LENGTH_V1, HEADER_LENGTH_V1 + VaultCrypto.SALT_LENGTH);
        byte[] payload = Arrays.copyOfRange(fileBytes, HEADER_LENGTH_V1 + VaultCrypto.SALT_LENGTH, fileBytes.length);
        return new LegacyVaultFile(new VaultCrypto.KdfParams(algorithmId, p1, p2, p3), salt, payload);
    }

    private static VaultFileV2 parseV2(byte[] fileBytes) {
        int offset = MAGIC.length + 1;
        boolean temRecuperacao = fileBytes[offset] != 0;
        offset += 1;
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

    private static Slot readSlot(byte[] fileBytes, int offset) {
        ByteBuffer buffer = ByteBuffer.wrap(fileBytes, offset, 1 + 3 * 4);
        int algorithmId = buffer.get() & 0xFF;
        int p1 = buffer.getInt();
        int p2 = buffer.getInt();
        int p3 = buffer.getInt();
        int saltStart = offset + 1 + 3 * 4;
        byte[] salt = Arrays.copyOfRange(fileBytes, saltStart, saltStart + VaultCrypto.SALT_LENGTH);
        int wrappedStart = saltStart + VaultCrypto.SALT_LENGTH;
        byte[] wrappedDek = Arrays.copyOfRange(fileBytes, wrappedStart, wrappedStart + VaultCrypto.WRAPPED_KEY_LENGTH);
        return new Slot(new VaultCrypto.KdfParams(algorithmId, p1, p2, p3), salt, wrappedDek);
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
    public static PasswordStorage unlock(char[] masterPassword) throws VaultCrypto.WrongPasswordException {
        Path dir = defaultDirectory();
        Path vaultFile = dir.resolve("vault.dat");
        try {
            return openAndMigrate(dir, Files.readAllBytes(vaultFile), masterPassword);
        } catch (VaultCrypto.WrongPasswordException primaryFailure) {
            // O arquivo principal não abriu. Antes de desistir, tenta o backup:
            // ele existe justamente para o caso de uma gravação interrompida.
            Path backupFile = dir.resolve("vault.bak");
            if (!Files.exists(backupFile)) {
                throw primaryFailure;
            }
            try {
                return openAndMigrate(dir, Files.readAllBytes(backupFile), masterPassword);
            } catch (IOException | VaultCrypto.WrongPasswordException backupFailure) {
                throw primaryFailure;
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static PasswordStorage openAndMigrate(Path dir, byte[] fileBytes, char[] masterPassword)
            throws VaultCrypto.WrongPasswordException {
        if (isV2(fileBytes)) {
            return openV2(dir, fileBytes, masterPassword);
        }
        return migrateLegacyToV2(dir, fileBytes, masterPassword);
    }

    private static PasswordStorage openV2(Path dir, byte[] fileBytes, char[] masterPassword)
            throws VaultCrypto.WrongPasswordException {
        VaultFileV2 parsed = parseV2(fileBytes);
        SecretKey wrapKey = VaultCrypto.deriveKey(
                masterPassword, parsed.passwordSlot().salt(), parsed.passwordSlot().params());
        // Se a senha estiver errada, desembrulhar a dek falha aqui.
        byte[] dekBytes = VaultCrypto.decryptBytes(parsed.passwordSlot().wrappedDek(), wrapKey);
        SecretKey dek = new SecretKeySpec(dekBytes, "AES");
        Arrays.fill(dekBytes, (byte) 0);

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
     * Abre um cofre no formato v1 (ou mais antigo), confere a senha, e migra
     * pro v2: sorteia uma dek nova, recifra o conteúdo com ela, e a senha
     * mestre passa a embrulhar a dek em vez de cifrar o conteúdo direto.
     */
    private static PasswordStorage migrateLegacyToV2(Path dir, byte[] fileBytes, char[] masterPassword)
            throws VaultCrypto.WrongPasswordException {
        LegacyVaultFile parsed = parseLegacy(fileBytes);
        SecretKey legacyContentKey = VaultCrypto.deriveKey(masterPassword, parsed.salt(), parsed.params());
        // Se a senha estiver errada, para aqui — antes de sortear qualquer
        // coisa nova ou tocar no disco.
        String content = VaultCrypto.decrypt(parsed.payload(), legacyContentKey);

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
        migrated.rewriteKeepingContent();
        return migrated;
    }

    private void rewrapPasswordSlot(char[] masterPassword) {
        byte[] newSalt = VaultCrypto.randomBytes(VaultCrypto.SALT_LENGTH);
        VaultCrypto.KdfParams target = VaultCrypto.KdfParams.current();
        SecretKey newWrapKey = VaultCrypto.deriveKey(masterPassword, newSalt, target);
        byte[] dekBytes = dek.getEncoded();
        byte[] wrappedDek = VaultCrypto.encryptBytes(dekBytes, newWrapKey);
        Arrays.fill(dekBytes, (byte) 0);
        this.passwordSlot = new Slot(target, newSalt, wrappedDek);
        this.passwordWrapKey = newWrapKey;
        rewriteKeepingContent();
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
     */
    public static PasswordStorage createNew(char[] masterPassword) {
        Path dir = defaultDirectory();
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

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
        storage.saveAll(storage.importLegacyEntries());
        storage.deleteLegacyFile();
        return storage;
    }

    /**
     * Restaura o cofre a partir de um arquivo de backup EXTERNO (fora da pasta
     * padrão do app — normalmente escolhido pelo usuário num seletor de
     * arquivos), substituindo o vault.dat atual pelo conteúdo do backup.
     *
     * A senha é conferida contra o PRÓPRIO ARQUIVO DE BACKUP antes de qualquer
     * coisa ser escrita em disco — o backup pode ter sido feito com um salt
     * diferente do cofre atual (todo backup carrega o seu próprio), então não
     * dá para reaproveitar a chave já derivada da sessão em curso. O backup
     * pode até estar num formato mais antigo (v1) do que o cofre atual (v2).
     *
     * O vault.dat atual (se existir) é preservado em vault.pre-restore.bak
     * ANTES de ser sobrescrito — um nome próprio, diferente do vault.bak que
     * unlock() já usa para outra finalidade (recuperar de uma gravação
     * incompleta). Reaproveitar vault.bak aqui faria a migração de formato,
     * que acontece dentro do unlock() no fim deste método, sobrescrever essa
     * cópia de segurança com o próprio backup recém-restaurado — perdendo
     * exatamente o estado que essa cópia deveria proteger.
     *
     * Termina chamando unlock(), que já sabe reabrir e, se preciso, migrar o
     * arquivo para o formato/algoritmo atual — o backup pode ter sido salvo
     * há muito tempo, com um KDF (ou até um formato de arquivo) diferente do
     * que o app usa hoje.
     */
    public static PasswordStorage restoreFromBackup(Path backupFile, char[] password)
            throws IOException, VaultCrypto.WrongPasswordException {
        Path dir = defaultDirectory();
        Files.createDirectories(dir);
        Path vaultFile = dir.resolve("vault.dat");
        Path preRestoreSnapshot = dir.resolve("vault.pre-restore.bak");

        byte[] backupBytes = Files.readAllBytes(backupFile);
        validatePassword(backupBytes, password); // só confere; nada é escrito ainda

        if (Files.exists(vaultFile)) {
            Files.copy(vaultFile, preRestoreSnapshot, StandardCopyOption.REPLACE_EXISTING);
        }
        Files.write(vaultFile, backupBytes);

        return unlock(password);
    }

    /** Confere se a senha abre o arquivo (v1 ou v2), sem gravar nada. */
    private static void validatePassword(byte[] fileBytes, char[] password) throws VaultCrypto.WrongPasswordException {
        if (isV2(fileBytes)) {
            VaultFileV2 parsed = parseV2(fileBytes);
            SecretKey wrapKey = VaultCrypto.deriveKey(password, parsed.passwordSlot().salt(), parsed.passwordSlot().params());
            VaultCrypto.decryptBytes(parsed.passwordSlot().wrappedDek(), wrapKey); // só valida
        } else {
            LegacyVaultFile parsed = parseLegacy(fileBytes);
            SecretKey key = VaultCrypto.deriveKey(password, parsed.salt(), parsed.params());
            VaultCrypto.decrypt(parsed.payload(), key); // só valida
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
            this.recoverySlot = new Slot(params, salt, wrappedDek);
            rewriteKeepingContent();
            return words;
        } finally {
            Arrays.fill(normalized, '\0');
        }
    }

    /** Desativa a frase de recuperação configurada (se existir). */
    public synchronized void removeRecoveryPhrase() {
        if (this.recoverySlot != null) {
            this.recoverySlot = null;
            rewriteKeepingContentInvalidatingBackup();
        }
    }

    /**
     * Tenta destravar o cofre pela FRASE DE RECUPERAÇÃO em vez da senha
     * mestre. Se der certo, devolve um {@link RecoveredVault}: o conteúdo já
     * está acessível (nada foi perdido), mas falta escolher uma senha mestre
     * nova antes de o cofre voltar a funcionar normalmente — ver
     * {@link RecoveredVault#finishWithNewMasterPassword}.
     */
    public static RecoveredVault unlockWithRecoveryPhrase(List<String> words) throws VaultCrypto.WrongPasswordException {
        Path dir = defaultDirectory();
        byte[] fileBytes;
        try {
            fileBytes = Files.readAllBytes(dir.resolve("vault.dat"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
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
                return parseEntries(VaultCrypto.decrypt(payload, dek));
            } catch (VaultCrypto.WrongPasswordException e) {
                // Não deveria acontecer: a dek já foi validada em unlockWithRecoveryPhrase.
                throw new IllegalStateException(e.getMessage(), e);
            }
        }

        /**
         * Confirma a recuperação: embrulha a MESMA dek com a senha mestre
         * nova (a frase de recuperação continua valendo, para o caso de
         * esquecer de novo) e grava o cofre já pronto pra uso normal.
         */
        public PasswordStorage finishWithNewMasterPassword(char[] newMasterPassword) {
            byte[] salt = VaultCrypto.randomBytes(VaultCrypto.SALT_LENGTH);
            VaultCrypto.KdfParams params = VaultCrypto.KdfParams.current();
            SecretKey wrapKey = VaultCrypto.deriveKey(newMasterPassword, salt, params);
            byte[] dekBytes = dek.getEncoded();
            byte[] wrappedDek = VaultCrypto.encryptBytes(dekBytes, wrapKey);
            Arrays.fill(dekBytes, (byte) 0);
            Slot passwordSlot = new Slot(params, salt, wrappedDek);
            PasswordStorage storage = new PasswordStorage(dir, dek, passwordSlot, recoverySlot, wrapKey, payload);
            storage.rewriteKeepingContentInvalidatingBackup();
            return storage;
        }
    }

    // ------------------------------------------------------------------
    // Leitura e gravação das credenciais
    // ------------------------------------------------------------------

    /** Lê o cofre (já em memória, descriptografado sob demanda) e devolve a lista de credenciais. */
    public List<PasswordEntry> loadAll() {
        try {
            return parseEntries(VaultCrypto.decrypt(encryptedPayload, dek));
        } catch (VaultCrypto.WrongPasswordException e) {
            // Não deveria acontecer: a dek já foi validada na abertura do cofre.
            // Se chegar aqui, o conteúdo em memória foi corrompido de alguma forma.
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    /**
     * Uma credencial por linha. Quebras de linha que façam parte do conteúdo
     * já foram "escapadas" pelo PasswordEntry.toLine(), então aqui todo "\n"
     * de verdade é mesmo o fim de uma credencial.
     */
    private static List<PasswordEntry> parseEntries(String content) {
        List<PasswordEntry> entries = new ArrayList<>();
        for (String line : content.split("\n")) {
            if (!line.isBlank()) {
                entries.add(PasswordEntry.fromLine(line));
            }
        }
        return entries;
    }

    /**
     * Criptografa a lista inteira e sobrescreve o arquivo.
     *
     * Reescrever tudo (em vez de tentar atualizar uma linha específica) é bem
     * mais simples e, com dezenas ou centenas de credenciais, não faz
     * diferença de desempenho. Com criptografia isso é ainda mais verdade:
     * o conteúdo é embaralhado como um bloco único, então não existe a opção
     * de "editar só um pedaço" do arquivo.
     */
    public void saveAll(List<PasswordEntry> entries) {
        writeContent(String.join("\n", entries.stream().map(PasswordEntry::toLine).toList()));
    }

    /** Cifra um conteúdo novo com a dek e grava. Usado por saveAll(). */
    private void writeContent(String content) {
        writeRaw(VaultCrypto.encrypt(content, dek));
    }

    /**
     * Regrava o arquivo reaproveitando o conteúdo cifrado JÁ EXISTENTE (a dek
     * não muda) — usado quando só um SLOT muda: migração de KDF, gerar/tirar
     * a frase de recuperação, ou concluir uma recuperação com senha nova. O
     * conteúdo em si não precisa ser descriptografado nem recifrado nesses
     * casos.
     */
    private void rewriteKeepingContent() {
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
    private void rewriteKeepingContentInvalidatingBackup() {
        rewriteKeepingContent();
        rewriteKeepingContent();
    }

    /**
     * Grava um payload já cifrado (com a dek) no formato v2 atual.
     *
     * A gravação é feita num arquivo temporário e só depois movida por cima do
     * cofre, com uma cópia do anterior em vault.bak. Assim, uma queda de energia
     * no meio da escrita nunca deixa o cofre pela metade.
     */
    private void writeRaw(byte[] payload) {
        this.encryptedPayload = payload;
        byte[] fileBytes = buildV2(payload);

        Path temporaryFile = vaultFile.resolveSibling("vault.dat.tmp");
        try {
            Files.write(temporaryFile, fileBytes);
            if (Files.exists(vaultFile)) {
                Files.copy(vaultFile, backupVaultFile, StandardCopyOption.REPLACE_EXISTING);
            }
            try {
                Files.move(temporaryFile, vaultFile,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporaryFile, vaultFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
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
     */
    private List<PasswordEntry> importLegacyEntries() {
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
            // Se o arquivo antigo estiver corrompido, seguimos com o cofre
            // vazio em vez de impedir o app de abrir.
            return new ArrayList<>();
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
