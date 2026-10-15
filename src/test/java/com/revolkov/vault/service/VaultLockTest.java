package com.revolkov.vault.service;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Instância única (B4): com a trava pega por um processo, um SEGUNDO processo
 * (outra JVM, como seria uma segunda janela do app) não consegue pegá-la — e
 * por isso nunca chega a abrir/gravar o cofre.
 */
class VaultLockTest extends VaultTestSupport {

    /** Roda em OUTRA JVM: tenta a trava e imprime o resultado. */
    public static final class Probe {
        public static void main(String[] args) throws Exception {
            try (VaultLock lock = VaultLock.tryAcquire(Path.of(args[0]))) {
                System.out.print(lock == null ? "LOCKED" : "ACQUIRED");
            }
        }
    }

    private String probeFromAnotherProcess() throws IOException, InterruptedException {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process process = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                Probe.class.getName(), vaultDir.toString())
                .redirectErrorStream(true)
                .start();
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "processo de teste não terminou");
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        assertEquals(0, process.exitValue(), out);
        return out;
    }

    @Test
    void segundoProcessoNaoPegaATrava() throws Exception {
        try (VaultLock first = VaultLock.tryAcquire(vaultDir)) {
            assertNotNull(first);
            assertEquals("LOCKED", probeFromAnotherProcess());
        }
        // Soltou: agora outro processo consegue.
        assertEquals("ACQUIRED", probeFromAnotherProcess());
    }

    @Test
    void segundaTravaNoMesmoProcessoTambemFalha() throws Exception {
        try (VaultLock first = VaultLock.tryAcquire(vaultDir)) {
            assertNotNull(first);
            assertNull(VaultLock.tryAcquire(vaultDir));
        }
        try (VaultLock again = VaultLock.tryAcquire(vaultDir)) {
            assertNotNull(again);
        }
    }

    @Test
    void travaNaoAtrapalhaOCofre() throws Exception {
        try (VaultLock lock = VaultLock.tryAcquire(vaultDir)) {
            assertNotNull(lock);
            PasswordStorage storage = PasswordStorage.createNew("x".toCharArray());
            storage.saveAll(someEntries(2));
            assertSameEntries(someEntries(2), PasswordStorage.unlock("x".toCharArray()).loadAll());
        }
    }

    /**
     * Sem conseguir criar o arquivo de trava, tryAcquire FALHA (exceção) em
     * vez de devolver uma "trava" vazia — é isso que faz o app recusar abrir
     * sem proteção, em vez de seguir como se estivesse tudo bem.
     */
    @Test
    void semConseguirCriarATravaFalhaEmVezDeSeguir() throws Exception {
        Path notAFolder = vaultDir.resolveSibling(vaultDir.getFileName() + "-arquivo");
        Files.writeString(notAFolder, "não é uma pasta");
        assertThrows(IOException.class, () -> VaultLock.tryAcquire(notAFolder));
    }
}
