package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Registro de backup DENTRO do cofre (BackupRecord): os estados que a página
 * Backups mostra — sem backup, criado, falha, alterações depois — e que o
 * registro acompanha o cofre certo depois de restaurar.
 */
class BackupRecordTest extends VaultTestSupport {

    private static final char[] PW = "Teste-Backup-123!".toCharArray();
    private static final long NOW = 1_760_100_000_000L;

    private Path dest(String name) throws IOException {
        Path d = tempDir.resolve("pendrive");
        Files.createDirectories(d);
        return d.resolve(name);
    }

    @Test
    void cofreNovoNaoTemRegistro() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        assertEquals(Optional.empty(), storage.backupRecord());
    }

    @Test
    void criarBackupGravaArquivoERegistroQueSobreviveAReabrir() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(someEntries(3));
        Path file = dest("revolkov-vault-2026-10-10.rvkv");

        BackupRecord record = storage.createBackup(file, NOW);

        assertEquals(NOW, record.createdAt());
        assertEquals("revolkov-vault-2026-10-10.rvkv", record.fileName());
        assertTrue(Files.exists(file));
        assertFalse(Files.exists(file.resolveSibling(file.getFileName() + ".tmp")));
        assertFalse(storage.changedSince(record));
        PasswordStorage reopened = PasswordStorage.unlock(PW);
        assertEquals(Optional.of(record), reopened.backupRecord());
        assertSameEntries(someEntries(3), reopened.loadAll()); // o registro não vira credencial
        // O próprio arquivo de backup abre com a senha e tem as mesmas credenciais.
        assertEquals(3, PasswordStorage.inspectBackup(file, PW).entryCount());
    }

    @Test
    void alteracoesDepoisDoBackupSaoDetectadas() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(someEntries(3));
        BackupRecord record = storage.createBackup(dest("a.rvkv"), NOW);

        // Só reordenar não é alteração.
        List<PasswordEntry> reordered = new ArrayList<>(someEntries(3));
        java.util.Collections.reverse(reordered);
        storage.saveAll(reordered);
        assertFalse(storage.changedSince(record));

        // Excluir é.
        storage.saveAll(someEntries(2));
        assertTrue(storage.changedSince(record));

        // Editar só as notas também é.
        List<PasswordEntry> edited = new ArrayList<>(someEntries(3));
        PasswordEntry e = edited.get(0);
        edited.set(0, new PasswordEntry(e.getService(), e.getAccount(), e.getPassword(), "", "nota nova",
                true, true, true, false, 12));
        storage.saveAll(edited);
        assertTrue(storage.changedSince(record));
        // Salvar credenciais mantém o registro (só o estado muda).
        assertEquals(Optional.of(record), PasswordStorage.unlock(PW).backupRecord());
    }

    @Test
    void novoBackupSubstituiORegistroAnterior() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(someEntries(2));
        storage.createBackup(dest("a.rvkv"), NOW);
        storage.saveAll(someEntries(4));
        BackupRecord second = storage.createBackup(dest("b.rvkv"), NOW + 60_000);

        assertEquals(Optional.of(second), PasswordStorage.unlock(PW).backupRecord());
        assertFalse(storage.changedSince(second));
    }

    @Test
    void restaurarTrazORegistroDoProprioBackup() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(someEntries(3));
        Path file = dest("a.rvkv");
        BackupRecord record = storage.createBackup(file, NOW);
        storage.saveAll(someEntries(5)); // depois do backup, o cofre mudou

        PasswordStorage restored = PasswordStorage.restoreFromBackup(file, PW);

        assertEquals(Optional.of(record), restored.backupRecord());
        assertFalse(restored.changedSince(record));
        assertSameEntries(someEntries(3), restored.loadAll());
    }

    @Test
    void outrosMetadadosSeguemJuntoNoBackup() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(someEntries(3));
        LeakCheckSummary summary = LeakCheckSummary.of(NOW - 1000, 3, someEntries(3).subList(0, 1));
        storage.saveLeakCheckSummary(summary);
        storage.createBackup(dest("a.rvkv"), NOW);

        assertEquals(Optional.of(summary), PasswordStorage.unlock(PW).leakCheckSummary());
    }

    @Test
    void falhaAoGravarODestinoNaoMudaNada() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(someEntries(3));
        byte[] before = Files.readAllBytes(vaultFile());
        Path impossible = tempDir.resolve("nao-existe").resolve("x.rvkv");

        assertThrows(IOException.class, () -> storage.createBackup(impossible, NOW));

        assertArrayEquals(before, Files.readAllBytes(vaultFile()));
        assertEquals(Optional.empty(), storage.backupRecord());
        assertEquals(Optional.empty(), PasswordStorage.unlock(PW).backupRecord());
    }

    @Test
    void backupGravadoMasCofreNaoRegistrouFicaComoAntes() throws Exception {
        PasswordStorage storage = PasswordStorage.createNew(PW);
        storage.saveAll(someEntries(3));
        // Uma PASTA no lugar do arquivo temporário do cofre faz a gravação do
        // vault.dat falhar, mas não a do backup (que vai para outro lugar).
        Files.createDirectory(vaultDir.resolve("vault.dat.tmp"));
        Path file = dest("a.rvkv");
        try {
            PasswordStorage.BackupNotRecordedException e = assertThrows(
                    PasswordStorage.BackupNotRecordedException.class, () -> storage.createBackup(file, NOW));
            assertEquals("a.rvkv", e.record().fileName());
        } finally {
            Files.deleteIfExists(vaultDir.resolve("vault.dat.tmp")); // writeRaw já costuma apagar
        }
        assertTrue(Files.exists(file));
        assertEquals(3, PasswordStorage.inspectBackup(file, PW).entryCount());
        assertEquals(Optional.empty(), storage.backupRecord());
        assertEquals(Optional.empty(), PasswordStorage.unlock(PW).backupRecord());
    }

    @Test
    void linhaDeRegistroIdaEVolta() {
        BackupRecord r = new BackupRecord(NOW, "backup | estranho ção.rvkv", BackupRecord.hashOf(List.of("a", "b")));
        assertEquals(Optional.of(r), BackupRecord.fromLine(r.toLine()));
        assertEquals(BackupRecord.hashOf(List.of("b", "a")), r.contentHash());
    }

    @Test
    void linhaEstragadaOuDeVersaoFuturaViraVazio() {
        String p = BackupRecord.LINE_PREFIX;
        for (String bad : new String[] {null, "", "x", p, p + "2|1|YQ|" + "0".repeat(64), p + "1|abc|YQ|" + "0".repeat(64),
                p + "1|1|!!|" + "0".repeat(64), p + "1|1|YQ|curto", p + "1|0|YQ|" + "0".repeat(64)}) {
            assertEquals(Optional.empty(), BackupRecord.fromLine(bad), String.valueOf(bad));
        }
    }
}
