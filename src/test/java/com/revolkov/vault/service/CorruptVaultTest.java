package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * vault.dat truncado/corrompido (B5): unlock() e unlockWithRecoveryPhrase()
 * só podem terminar com WrongPasswordException ou VaultFileException — nunca
 * IndexOutOfBounds, IllegalState, OutOfMemory ou outra exceção solta.
 */
class CorruptVaultTest extends VaultTestSupport {

    private static final int PASSWORD_SLOT_OFFSET = 6;  // "RVKV" + versão + indicador de frase
    private static final int SLOT_LENGTH = 89;

    private PasswordStorage.VaultFileException assertFileError(byte[] vaultBytes) throws Exception {
        Files.write(vaultFile(), vaultBytes);
        return assertThrows(PasswordStorage.VaultFileException.class,
                () -> PasswordStorage.unlock(FIXTURE_PASSWORD_2.toCharArray()));
    }

    @Test
    void cofreTruncadoEmQualquerPontoDoCabecalhoDaErroTratado() throws Exception {
        byte[] full = fixture("v2-com-frase.dat");
        int headerEnd = PASSWORD_SLOT_OFFSET + 2 * SLOT_LENGTH;
        for (int length = 0; length <= headerEnd + 30; length++) {
            PasswordStorage.VaultFileException e = assertFileError(Arrays.copyOf(full, length));
            assertEquals(PasswordStorage.VaultFileException.Reason.CORRUPT, e.reason(), "tamanho " + length);
        }
    }

    @Test
    void conteudoTruncadoComSenhaCertaDaErroTratado() throws Exception {
        byte[] full = fixture("v2-com-frase.dat");
        PasswordStorage.VaultFileException e = assertFileError(Arrays.copyOf(full, full.length - 1));
        assertEquals(PasswordStorage.VaultFileException.Reason.CORRUPT, e.reason());
    }

    @Test
    void kdfDesconhecidoDaErroTratado() throws Exception {
        byte[] bytes = fixture("v2-com-frase.dat");
        bytes[PASSWORD_SLOT_OFFSET] = 9; // id de algoritmo que não existe
        assertEquals(PasswordStorage.VaultFileException.Reason.CORRUPT, assertFileError(bytes).reason());
    }

    @Test
    void parametroDeMemoriaAbsurdoNaoTentaAlocar() throws Exception {
        byte[] bytes = fixture("v2-com-frase.dat");
        ByteBuffer.wrap(bytes, PASSWORD_SLOT_OFFSET + 1, 4).putInt(Integer.MAX_VALUE);
        assertEquals(PasswordStorage.VaultFileException.Reason.CORRUPT, assertFileError(bytes).reason());
    }

    @Test
    void versaoMaisNovaDoFormatoEhIdentificada() throws Exception {
        byte[] bytes = fixture("v2-com-frase.dat");
        bytes[4] = 7;
        assertEquals(PasswordStorage.VaultFileException.Reason.NEWER_VERSION, assertFileError(bytes).reason());
    }

    @Test
    void indicadorDeSlotInvalidoDaErroTratado() throws Exception {
        byte[] bytes = fixture("v2-com-frase.dat");
        bytes[5] = 5;
        assertEquals(PasswordStorage.VaultFileException.Reason.CORRUPT, assertFileError(bytes).reason());
    }

    @Test
    void frasedeRecuperacaoEmCofreTruncadoDaErroTratado() throws Exception {
        byte[] full = fixture("v2-com-frase.dat");
        for (int length : new int[]{0, 5, 100, PASSWORD_SLOT_OFFSET + 2 * SLOT_LENGTH + 10, full.length - 1}) {
            Files.write(vaultFile(), Arrays.copyOf(full, length));
            Exception e = assertThrows(Exception.class, () -> PasswordStorage.unlockWithRecoveryPhrase(fixturePhrase()));
            assertTrue(e instanceof PasswordStorage.VaultFileException || e instanceof VaultCrypto.WrongPasswordException,
                    "tamanho " + length + ": " + e);
        }
    }

    @Test
    void cofreAusenteViraErroDeLeitura() {
        PasswordStorage.VaultFileException e = assertThrows(PasswordStorage.VaultFileException.class,
                () -> PasswordStorage.unlock(FIXTURE_PASSWORD_2.toCharArray()));
        assertEquals(PasswordStorage.VaultFileException.Reason.IO, e.reason());
    }

    @Test
    void cofreDanificadoCaiParaOVaultBakEAvisa() throws Exception {
        byte[] good = fixture("v2-com-frase.dat");
        byte[] damaged = Arrays.copyOf(good, 50);
        Files.write(vaultDir.resolve("vault.bak"), good);
        Files.write(vaultFile(), damaged);

        PasswordStorage storage = PasswordStorage.unlock(FIXTURE_PASSWORD_2.toCharArray());

        assertTrue(storage.wasOpenedFromBackup());
        assertSameEntries(fixtureEntries("B"), storage.loadAll());
        // O arquivo danificado é guardado à parte antes do próximo save.
        try (var files = Files.list(vaultDir)) {
            byte[] kept = files.filter(p -> p.getFileName().toString().startsWith("vault.damaged-"))
                    .findFirst().map(p -> {
                        try {
                            return Files.readAllBytes(p);
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    }).orElseThrow();
            assertArrayEquals(damaged, kept);
        }
    }

    @Test
    void senhaErradaComBackupPresenteContinuaSendoSenhaErrada() throws Exception {
        byte[] good = fixture("v2-com-frase.dat");
        Files.write(vaultFile(), good);
        Files.write(vaultDir.resolve("vault.bak"), good);
        assertThrows(VaultCrypto.WrongPasswordException.class, () -> PasswordStorage.unlock("errada".toCharArray()));
    }
}
