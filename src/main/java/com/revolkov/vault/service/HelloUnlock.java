package com.revolkov.vault.service;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * Desbloqueio com o Windows Hello: um ATALHO para a senha mestre, que continua
 * sendo a chave principal do cofre.
 *
 * Como funciona: o Windows cria, no chip de segurança (TPM) desta máquina,
 * uma chave só deste app, que só assina depois de o Hello confirmar a pessoa
 * (PIN, rosto ou digital). Ao ativar, o app sorteia um desafio e pede a
 * assinatura dele; a assinatura (RSA PKCS#1 v1.5 — sempre a mesma para o
 * mesmo desafio) vira, por SHA-256, a chave que embrulha uma cópia da dek do
 * cofre. Para abrir: assinar o mesmo desafio de novo → mesma chave → dek.
 *
 * Fica num arquivo À PARTE (hello.dat, ao lado do vault.dat), e não dentro
 * do cofre: o formato do cofre não muda (versões anteriores continuam
 * abrindo), os backups nunca levam esse acesso (ele só funcionaria nesta
 * máquina mesmo), e desligar é só apagar o arquivo e a chave do Windows.
 *
 * A senha mestre volta a ser exigida depois de {@link #MAX_AGE_MS} sem ser
 * usada (como nos outros gerenciadores: para ninguém esquecê-la). A data do
 * último uso vai duas vezes no arquivo: em claro, só para a tela decidir
 * antes de pedir o PIN, e cifrada com a dek — é esta que vale, então mexer
 * no arquivo não adia o prazo.
 *
 *     [ "RVHL" 4B ][ versão=1 1B ][ desafio 32B ][ dek embrulhada 60B ]
 *     [ último uso da senha, em claro 8B ][ último uso, cifrado com a dek 36B ]
 */
public final class HelloUnlock {

    /** A ponte com o Windows (o auxiliar revolkov-hello.exe); os testes trocam por uma falsa. */
    public interface Bridge {
        /** true se o Windows Hello está configurado e disponível para apps nesta conta. */
        boolean available();

        /** Cria (ou recria) a chave {@code name} e já assina {@code challenge}. Abre a janela do Hello. */
        byte[] createAndSign(String name, byte[] challenge) throws HelloException;

        /** Assina {@code challenge} com a chave {@code name}. Abre a janela do Hello. */
        byte[] sign(String name, byte[] challenge) throws HelloException;

        /** Apaga a chave {@code name} do Windows (sem janela). Falhar aqui não impede desligar. */
        void remove(String name);
    }

    /** O Windows Hello não confirmou: a pessoa cancelou, a chave sumiu, o Hello não está disponível... */
    public static final class HelloException extends Exception {
        public enum Reason { CANCELED, NOT_FOUND, UNAVAILABLE, LOCKED, FAILED }

        private final Reason reason;

        public HelloException(Reason reason, String detail) {
            super(detail);
            this.reason = reason;
        }

        public Reason reason() {
            return reason;
        }
    }

    /** Faz mais de {@link #MAX_AGE_MS} que a senha mestre não é usada: pedir a senha. */
    public static final class ExpiredException extends Exception {
        public ExpiredException() {
            super("senha mestre não usada no prazo");
        }
    }

    /** O acesso pelo Hello não abre o cofre atual (ex.: backup restaurado): foi desligado. */
    public static final class InvalidException extends Exception {
        public InvalidException(String detail) {
            super(detail);
        }
    }

    public static final long MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000;
    static final String FILE_NAME = "hello.dat";
    private static final byte[] MAGIC = {'R', 'V', 'H', 'L'};
    private static final byte VERSION = 1;
    private static final int CHALLENGE_LENGTH = 32;
    private static final int STAMP_CIPHER_LENGTH = VaultCrypto.IV_LENGTH + 8 + 16;
    private static final int FILE_LENGTH = MAGIC.length + 1 + CHALLENGE_LENGTH
            + VaultCrypto.WRAPPED_KEY_LENGTH + 8 + STAMP_CIPHER_LENGTH;

    private HelloUnlock() {
    }

    private record HelloFile(byte[] challenge, byte[] wrappedDek, long plainStamp, byte[] stampCipher) {
    }

    private static Path file() {
        return PasswordStorage.defaultDirectory().resolve(FILE_NAME);
    }

    /** true se o desbloqueio pelo Hello está ligado neste cofre (nesta máquina). */
    public static boolean isEnabled() {
        return Files.exists(file());
    }

    /**
     * Nome da chave no Windows. Inclui um resumo da pasta do cofre, para que
     * cofres em pastas diferentes (como os dos testes) não usem a mesma chave.
     */
    public static String keyName() {
        String folder = PasswordStorage.defaultDirectory().toAbsolutePath().normalize().toString().toLowerCase();
        return "REVOLKOV VAULT " + HexFormat.of().formatHex(sha256(folder.getBytes(StandardCharsets.UTF_8)), 0, 4);
    }

    /**
     * Liga o desbloqueio pelo Hello para o cofre aberto (quem chama já
     * conferiu a senha mestre). Abre a janela do Hello. Falhou = nada foi
     * gravado.
     */
    public static void enable(PasswordStorage storage, Bridge bridge, long now) throws HelloException, IOException {
        byte[] challenge = VaultCrypto.randomBytes(CHALLENGE_LENGTH);
        byte[] signature = bridge.createAndSign(keyName(), challenge);
        byte[] dekBytes = storage.dekCopy();
        try {
            SecretKey wrapKey = wrapKeyFrom(signature);
            byte[] wrappedDek = VaultCrypto.encryptBytes(dekBytes, wrapKey);
            write(new HelloFile(challenge, wrappedDek, now, stamp(now, dekBytes)));
        } finally {
            Arrays.fill(dekBytes, (byte) 0);
            Arrays.fill(signature, (byte) 0);
        }
    }

    /**
     * A senha mestre acabou de abrir o cofre: renova o prazo do Hello. Sem o
     * Hello ligado, não faz nada. Uma falha aqui só antecipa o pedido da
     * senha; não impede de usar o cofre.
     */
    public static void recordMasterUnlock(PasswordStorage storage, long now) {
        if (!isEnabled()) {
            return;
        }
        byte[] dekBytes = storage.dekCopy();
        try {
            HelloFile current = read();
            write(new HelloFile(current.challenge(), current.wrappedDek(), now, stamp(now, dekBytes)));
        } catch (IOException | RuntimeException e) {
            AppLog.plain("prazo do Windows Hello não renovado", e);
        } finally {
            Arrays.fill(dekBytes, (byte) 0);
        }
    }

    /** true se já passou o prazo e a senha mestre vai ser pedida (decidido ANTES de abrir a janela do Hello). */
    public static boolean expired(long now) {
        try {
            return now - read().plainStamp() > MAX_AGE_MS;
        } catch (IOException | RuntimeException e) {
            return true;
        }
    }

    /**
     * Abre o cofre pelo Hello (abre a janela do Hello).
     *
     * @throws HelloException  a pessoa cancelou ou o Hello falhou — o cofre continua fechado
     * @throws ExpiredException faz mais de 7 dias sem a senha mestre — pedir a senha
     * @throws InvalidException o acesso não abre este cofre; ele JÁ foi desligado
     */
    public static PasswordStorage unlock(Bridge bridge, long now)
            throws HelloException, ExpiredException, InvalidException, PasswordStorage.VaultFileException {
        HelloFile f;
        try {
            f = read();
        } catch (IOException | RuntimeException e) {
            disable(bridge);
            throw new InvalidException("hello.dat ilegível");
        }
        if (now - f.plainStamp() > MAX_AGE_MS) {
            throw new ExpiredException();
        }
        byte[] signature = bridge.sign(keyName(), f.challenge());
        byte[] dekBytes = null;
        try {
            dekBytes = VaultCrypto.decryptBytes(f.wrappedDek(), wrapKeyFrom(signature));
            long lastMaster = readStamp(f.stampCipher(), dekBytes);
            if (now - lastMaster > MAX_AGE_MS) {
                throw new ExpiredException(); // a data em claro foi mexida: vale a cifrada
            }
            return PasswordStorage.unlockWithDek(dekBytes);
        } catch (VaultCrypto.WrongPasswordException e) {
            // A assinatura não abre a dek (chave do Windows recriada) ou a dek
            // não abre o cofre atual (backup restaurado): esse acesso morreu.
            disable(bridge);
            throw new InvalidException("o acesso pelo Windows Hello não abre o cofre atual");
        } finally {
            Arrays.fill(signature, (byte) 0);
            if (dekBytes != null) {
                Arrays.fill(dekBytes, (byte) 0);
            }
        }
    }

    /** Desliga: apaga o hello.dat e a chave do Windows. Sem o arquivo, não sobra acesso nenhum. */
    public static void disable(Bridge bridge) {
        try {
            Files.deleteIfExists(file());
        } catch (IOException e) {
            AppLog.plain("hello.dat não pôde ser apagado", e);
        }
        if (bridge != null) {
            bridge.remove(keyName());
        }
    }

    // ------------------------------------------------------------------

    private static SecretKey wrapKeyFrom(byte[] signature) {
        MessageDigest md = digest();
        md.update("REVOLKOV-VAULT-HELLO-v1".getBytes(StandardCharsets.US_ASCII));
        md.update(signature);
        byte[] key = md.digest();
        try {
            return new SecretKeySpec(key, "AES");
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    private static byte[] stamp(long when, byte[] dekBytes) {
        return VaultCrypto.encryptBytes(ByteBuffer.allocate(8).putLong(when).array(), new SecretKeySpec(dekBytes, "AES"));
    }

    private static long readStamp(byte[] cipher, byte[] dekBytes) throws VaultCrypto.WrongPasswordException {
        return ByteBuffer.wrap(VaultCrypto.decryptBytes(cipher, new SecretKeySpec(dekBytes, "AES"))).getLong();
    }

    private static HelloFile read() throws IOException {
        byte[] b = Files.readAllBytes(file());
        if (b.length != FILE_LENGTH || !Arrays.equals(Arrays.copyOfRange(b, 0, MAGIC.length), MAGIC) || b[MAGIC.length] != VERSION) {
            throw new IOException("hello.dat em formato desconhecido");
        }
        ByteBuffer buf = ByteBuffer.wrap(b, MAGIC.length + 1, b.length - MAGIC.length - 1);
        byte[] challenge = new byte[CHALLENGE_LENGTH];
        buf.get(challenge);
        byte[] wrapped = new byte[VaultCrypto.WRAPPED_KEY_LENGTH];
        buf.get(wrapped);
        long plain = buf.getLong();
        byte[] stampCipher = new byte[STAMP_CIPHER_LENGTH];
        buf.get(stampCipher);
        return new HelloFile(challenge, wrapped, plain, stampCipher);
    }

    /** Grava num temporário e move por cima: nunca fica um hello.dat pela metade. */
    private static void write(HelloFile f) throws IOException {
        ByteBuffer buf = ByteBuffer.allocate(FILE_LENGTH);
        buf.put(MAGIC).put(VERSION).put(f.challenge()).put(f.wrappedDek()).putLong(f.plainStamp()).put(f.stampCipher());
        Path target = file();
        Files.createDirectories(target.getParent());
        Path tmp = target.resolveSibling(FILE_NAME + ".tmp");
        Files.write(tmp, buf.array());
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] sha256(byte[] data) {
        return digest().digest(data);
    }
}
