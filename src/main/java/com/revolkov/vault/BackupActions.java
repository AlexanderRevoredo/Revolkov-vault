package com.revolkov.vault;

import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.service.AppLog;
import com.revolkov.vault.service.AutoBackup;
import com.revolkov.vault.service.BackupFailure;
import com.revolkov.vault.service.CsvExporter;
import com.revolkov.vault.service.PasswordStorage;
import com.revolkov.vault.service.SecureDelete;
import com.revolkov.vault.service.UserPreferences;
import com.revolkov.vault.service.VaultCrypto;
import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * As ações de backup: criar, restaurar, verificar, escolher a pasta do
 * backup automático e exportar CSV. Usadas pela página Backups e também de
 * outros lugares (troca de senha mestre, primeira execução, build de
 * avaliação vencido) — por isso ficam fora da página.
 */
final class BackupActions {

    private final AppContext app;

    BackupActions(AppContext app) {
        this.app = app;
    }

    /**
     * "Criar backup": grava uma cópia do cofre criptografado (.rvkv) onde o
     * usuário escolher — pendrive, nuvem, outro disco.
     *
     * Para restaurar, basta copiar o arquivo por cima do vault.dat na pasta
     * do app; ele abre com a mesma senha mestre que tinha quando foi salvo.
     * O cabeçalho do arquivo carrega os parâmetros do algoritmo, então um
     * backup antigo continua abrindo mesmo depois de o app mudar de KDF.
     *
     * Pede a senha mestre antes, pelo mesmo motivo do "Ver senha": impedir que
     * alguém que encontre o app aberto e sem supervisão leve o cofre embora
     * num pendrive.
     */
    void createBackup() {
        if (!app.confirmMasterPassword(app.text("confirm.header.backup"))) {
            return;
        }

        FileChooser chooser = new FileChooser();
        chooser.setTitle(app.text("backup.chooser.title"));
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(app.text("backup.chooser.filter"), "*.rvkv"));
        chooser.setInitialFileName("revolkov-vault-" + LocalDate.now() + ".rvkv");

        File destino = chooser.showSaveDialog(app.window());
        if (destino == null) {
            return; // usuário fechou a janela de "salvar como"
        }

        Path file = destino.toPath();
        try {
            // Grava o arquivo, confere lendo de volta e SÓ ENTÃO registra no
            // cofre (ver PasswordStorage.createBackup). Falha = nada muda.
            app.storage().createBackup(file, System.currentTimeMillis());
            // Zera o lembrete dos 30 dias (ver MainApp.checkBackupReminder): a
            // partir de agora, o conteúdo do cofre existe fora desta máquina.
            UserPreferences.saveLastBackupAt(System.currentTimeMillis());
            app.refreshIfShown("backup");
            app.status(app.text("status.backup.success", destino.getName()), true);
            showCreated(file, false);
        } catch (PasswordStorage.BackupNotRecordedException e) {
            // O arquivo existe e confere, mas o cofre não guardou o registro:
            // a página continua mostrando o estado de antes (não diz "em dia").
            AppLog.plain("backup criado, mas o registro no cofre falhou", e);
            showCreated(file, true);
        } catch (IOException e) {
            // Pendrive removido no meio, pasta sem permissão de escrita, disco
            // cheio... nada disso pode derrubar o app, nem marcar como feito.
            AppLog.plain("falha ao criar o backup do cofre", e);
            app.dialogs().error(failureText(e, file));
        }
    }

    /**
     * Mensagem de falha do backup em linguagem simples, por motivo (ver
     * BackupFailure). Só o caso "outro" mostra o detalhe técnico, porque aí
     * ele é a única pista. Em todos: nada foi marcado como feito.
     */
    String failureText(IOException e, Path file) {
        Path folder = file.toAbsolutePath().getParent();
        String where = folder == null ? file.toString() : folder.toString();
        String reason = switch (BackupFailure.classify(e, file)) {
            case DESTINATION_UNAVAILABLE -> app.text("backup.failed.unavailable", where);
            case NO_PERMISSION -> app.text("backup.failed.permission", where);
            case NO_SPACE -> app.text("backup.failed.space", where);
            case VERIFY_FAILED -> app.text("backup.failed.verify");
            case OTHER -> app.text("error.backup.failed", String.valueOf(e.getMessage()));
        };
        return reason + "\n\n" + app.text("backup.failed.nothing.changed");
    }

    /**
     * Confirmação depois de criar o backup: nome do arquivo, pasta e a
     * conferência que foi feita de verdade (o arquivo foi lido de volta e é
     * idêntico ao gerado). "Abrir pasta" abre o Explorer na pasta do backup.
     */
    void showCreated(Path file, boolean notRecorded) {
        Alert alert = new Alert(notRecorded ? Alert.AlertType.WARNING : Alert.AlertType.INFORMATION);
        alert.setTitle(app.text("backup.created.title"));
        alert.setHeaderText(app.text(notRecorded ? "backup.created.unrecorded.header" : "backup.created.header"));
        Path folder = file.toAbsolutePath().getParent();
        String body = app.text("backup.created.body", file.getFileName().toString(), folder == null ? "" : folder.toString())
                + "\n\n" + app.text("backup.created.verified")
                + (notRecorded ? "\n\n" + app.text("backup.created.unrecorded.body") : "");
        Dialogs.setWrappingContent(alert, body);
        ((Label) alert.getDialogPane().getContent()).setMaxWidth(440);
        app.styleDialog(alert);
        ButtonType openFolder = new ButtonType(app.text("backup.created.open.folder"), ButtonBar.ButtonData.LEFT);
        ButtonType ok = new ButtonType(app.text("button.close"), ButtonBar.ButtonData.OK_DONE);
        boolean canOpen = folder != null && java.awt.Desktop.isDesktopSupported()
                && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.OPEN);
        if (canOpen) {
            alert.getButtonTypes().setAll(openFolder, ok);
        } else {
            alert.getButtonTypes().setAll(ok);
        }
        if (alert.showAndWait().orElse(ok) == openFolder) {
            try {
                java.awt.Desktop.getDesktop().open(folder.toFile());
            } catch (IOException | RuntimeException ex) {
                AppLog.plain("falha ao abrir a pasta do backup", ex);
                app.status(app.text("backup.created.open.failed"), false);
            }
        }
    }

    /**
     * Escolher (ou trocar) a pasta do backup automático. Pede a senha mestre
     * antes, como o backup manual: mandar cópias do cofre para uma pasta é
     * exatamente o que alguém com o app aberto e sem supervisão faria. Confere
     * que dá para gravar e já cria a primeira cópia, para a pessoa ver que
     * funciona.
     */
    void chooseAutoBackupFolder() {
        if (!app.confirmMasterPassword(app.text("confirm.header.autobackup"))) {
            return;
        }
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle(app.text("autobackup.chooser.title"));
        Path current = UserPreferences.loadAutoBackupDir();
        if (current != null && Files.isDirectory(current)) {
            chooser.setInitialDirectory(current.toFile());
        }
        File chosen = chooser.showDialog(app.window());
        if (chosen == null) {
            return;
        }
        Path folder = chosen.toPath();
        long now = System.currentTimeMillis();
        try {
            AutoBackup.checkWritable(folder);
            AutoBackup.Result r = AutoBackup.runIfNeeded(app.storage(), folder, now, true);
            UserPreferences.saveAutoBackupDir(folder);
            UserPreferences.saveLastBackupAt(now);
            app.refreshIfShown("backup");
            app.status(app.text("autobackup.turned.on", r.file().getFileName().toString()), true);
        } catch (PasswordStorage.BackupNotRecordedException e) {
            UserPreferences.saveAutoBackupDir(folder); // a cópia existe e confere
            app.refreshIfShown("backup");
            showCreated(e.record() == null ? folder : folder.resolve(e.record().fileName()), true);
        } catch (IOException e) {
            // Não liga: uma pasta que já falhou na primeira cópia só daria
            // uma falsa sensação de proteção.
            AppLog.plain("pasta do backup automático recusada", e);
            app.dialogs().error(failureText(e, folder.resolve("x.rvkv")));
        }
    }

    /**
     * Depois de mudar QUEM abre o cofre (senha mestre trocada, frase gerada
     * de novo ou removida): se o backup automático está ligado, cria já uma
     * cópia nova — que abre com o acesso atual. As cópias anteriores da pasta
     * continuam abrindo com o acesso de antes (senha e frase da época).
     * Devolve o texto para mostrar ("" se o recurso está desligado).
     */
    String afterAccessChange() {
        Path folder = UserPreferences.loadAutoBackupDir();
        PasswordStorage storage = app.storage();
        if (storage == null || folder == null) {
            return "";
        }
        long now = System.currentTimeMillis();
        try {
            AutoBackup.Result r = AutoBackup.runIfNeeded(storage, folder, now, true);
            UserPreferences.saveLastBackupAt(now);
            UserPreferences.clearAutoBackupFailure();
            return app.text("access.change.auto.done", r.file().getFileName().toString());
        } catch (PasswordStorage.BackupNotRecordedException e) {
            UserPreferences.saveLastBackupAt(now);
            return app.text("access.change.auto.done", e.record().fileName());
        } catch (IOException | RuntimeException e) {
            AppLog.plain("cópia automática depois de mudar o acesso falhou", e);
            BackupFailure.Reason reason = e instanceof IOException io
                    ? BackupFailure.classify(io, folder.resolve("x.rvkv")) : BackupFailure.Reason.OTHER;
            UserPreferences.saveAutoBackupFailure(now, reason.name());
            return app.text("access.change.auto.failed",
                    app.text("autobackup.reason." + reason.name().toLowerCase(java.util.Locale.ROOT)));
        }
    }

    /** Mesma coisa, mostrando o resultado numa janela (frase gerada/removida). */
    void notifyAfterAccessChange() {
        String note = afterAccessChange();
        if (!note.isEmpty()) {
            app.dialogs().info(app.text("access.change.auto.header"), note);
        }
    }

    /**
     * Botão "Restaurar": substitui todas as credenciais atuais pelas de um
     * arquivo de backup escolhido pelo usuário.
     *
     * Diferente do "Ver senha"/"Copiar senha" (que conferem a senha do cofre
     * JÁ ABERTO), aqui a senha digitada é conferida contra o PRÓPRIO ARQUIVO
     * escolhido — pode ser um backup antigo, ou até de uma senha mestre já
     * trocada, então a validação tem que ser contra o arquivo, não contra a
     * sessão atual.
     */
    void restore() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(app.text("restore.chooser.title"));
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(app.text("backup.chooser.filter"), "*.rvkv"));

        File arquivo = chooser.showOpenDialog(app.window());
        if (arquivo == null) {
            return; // usuário fechou a janela de "abrir"
        }

        PasswordStorage restaurado = askRestorePassword(arquivo, true);
        if (restaurado != null) {
            app.vaultRestored(restaurado);
            app.status(app.text("status.restore.success", arquivo.getName()), true);
        }
    }

    /**
     * Janela "digite a senha mestre do backup". Se a senha abrir o arquivo,
     * já EXECUTA a restauração ali dentro (grava o vault.dat e zera o
     * lembrete de backup) e devolve o cofre restaurado; null se não
     * restaurou. Quem chama decide o que fazer com a tela (trocar a lista
     * atual, ou seguir para a interface na primeira execução).
     *
     * confirmReplace=false na primeira execução: não há cofre atual para
     * substituir, então não faz sentido perguntar "substituir as N atuais?".
     *
     * Pede confirmação por dentro do próprio cabeçalho do diálogo (menciona
     * o nome do arquivo e o que vai acontecer), em vez de um segundo popup de
     * "tem certeza?" separado — menos cliques, mesma clareza.
     */
    PasswordStorage askRestorePassword(File backupFile, boolean confirmReplace) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(app.text("restore.title"));
        dialog.setHeaderText(app.text("restore.header", backupFile.getName()));
        app.styleDialog(dialog);

        PasswordField field = new PasswordField();
        field.setPromptText(app.text("prompt.master"));
        Label error = new Label();
        error.getStyleClass().add("error-label");
        VBox content = new VBox(10, field, error, Widgets.screenReaderLabel(app.text("prompt.master"), field));
        dialog.getDialogPane().setContent(content);

        ButtonType okType = new ButtonType(app.text("button.restore"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);

        Node okButton = dialog.getDialogPane().lookupButton(okType);
        field.setOnAction(e -> ((Button) okButton).fire()); // Enter confirma
        PasswordStorage[] restored = {null};
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            char[] typed = field.getText().toCharArray();
            try {
                // 1) Confere o backup INTEIRO (senha + conteúdo + cada
                //    credencial) sem gravar nada.
                PasswordStorage.BackupCheck checked = PasswordStorage.inspectBackup(backupFile.toPath(), typed);
                // 2) Só agora, sabendo quantas credenciais ele tem, pede a
                //    confirmação — o cofre atual ainda está intocado.
                if (confirmReplace && !confirmRestore(backupFile.getName(), checked.entryCount())) {
                    return; // desistiu: a janela fecha sem restaurar nada
                }
                // 3) Grava (temporário + move; volta ao anterior se falhar).
                restored[0] = PasswordStorage.restoreFromBackup(checked, typed);

                UserPreferences.saveLastBackupAt(System.currentTimeMillis());
            } catch (VaultCrypto.WrongPasswordException e) {
                // Esperado quando a senha não bate; só o TIPO vai para o log
                // (nunca a mensagem — vem do decrypt do backup).
                AppLog.fineVault("senha mestre não abriu o backup selecionado", e);
                error.setText(app.text("error.master.wrong.backup"));
                event.consume();
            } catch (IOException e) {
                // Arquivo apagado/movido entre a escolha e o clique, pendrive
                // removido, permissão negada... o backup em si não é confiável
                // o bastante para presumir que vai continuar existindo.
                AppLog.plain("falha de IO ao restaurar backup", e);
                error.setText(app.text("error.restore.failed", e.getMessage()));
                event.consume();
            } catch (PasswordStorage.VaultFileException e) {
                // Backup truncado/corrompido/de versão mais nova: o cofre
                // atual não foi tocado.
                AppLog.vault("backup selecionado não é um cofre legível", e);
                error.setText(e.reason() == PasswordStorage.VaultFileException.Reason.IO
                        ? app.text("error.restore.failed", e.getMessage())
                        : app.text("error.restore.corrupt"));
                event.consume();
            } finally {
                java.util.Arrays.fill(typed, '\0');
            }
        });

        Optional<ButtonType> result = dialog.showAndWait();
        return result.isPresent() && result.get() == okType ? restored[0] : null;
    }

    /** "Este backup tem N credenciais; substituir o cofre atual (M)?" */
    private boolean confirmRestore(String fileName, int backupCount) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.setTitle(app.text("restore.title"));
        alert.setHeaderText(app.text(backupCount == 1 ? "restore.confirm.header.one" : "restore.confirm.header.other",
                fileName, backupCount));
        Dialogs.setWrappingContent(alert, app.text("restore.confirm.content", app.entries().size()));
        app.styleDialog(alert);
        ButtonType okType = new ButtonType(app.text("button.restore"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(okType, cancelType);
        Dialogs.enterCancels(alert.getDialogPane(), okType, cancelType); // substitui o cofre atual
        return alert.showAndWait().orElse(cancelType) == okType;
    }

    /**
     * "Verificar um backup": escolhe um .rvkv, pede a senha mestre DAQUELE
     * backup e o lê por inteiro (senha, conteúdo e cada credencial) com o
     * mesmo inspectBackup da restauração — mas sem gravar nada. Responde se
     * ele abriria, quantas credenciais tem e de quando é o arquivo.
     */
    void verify() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(app.text("verify.chooser.title"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(app.text("backup.chooser.filter"), "*.rvkv"));
        File file = chooser.showOpenDialog(app.window());
        if (file == null) {
            return;
        }
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(app.text("verify.title"));
        dialog.setHeaderText(app.text("verify.header", file.getName()));
        app.styleDialog(dialog);
        Label help = new Label(app.text("verify.help"));
        help.setWrapText(true);
        help.setMaxWidth(380);
        help.getStyleClass().add("field-help");
        PasswordField field = new PasswordField();
        field.setPromptText(app.text("prompt.master"));
        Label error = new Label();
        error.setWrapText(true);
        error.setMaxWidth(380);
        error.getStyleClass().add("error-label");
        dialog.getDialogPane().setContent(new VBox(10, help, field, error, Widgets.screenReaderLabel(app.text("prompt.master"), field)));
        ButtonType okType = new ButtonType(app.text("verify.button"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);
        Node okButton = dialog.getDialogPane().lookupButton(okType);
        field.setOnAction(e -> ((Button) okButton).fire());
        int[] count = {-1};
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            char[] typed = field.getText().toCharArray();
            try {
                count[0] = PasswordStorage.inspectBackup(file.toPath(), typed).entryCount();
            } catch (VaultCrypto.WrongPasswordException e) {
                AppLog.fineVault("senha não abriu o backup a verificar", e);
                error.setText(app.text("verify.wrong.password"));
                event.consume();
            } catch (PasswordStorage.VaultFileException e) {
                AppLog.vault("backup a verificar não é um cofre legível", e);
                error.setText(app.vaultFileErrorText(e));
                event.consume();
            } catch (IOException e) {
                AppLog.plain("falha de IO ao verificar backup", e);
                error.setText(app.text("verify.unreadable", String.valueOf(e.getMessage())));
                event.consume();
            } finally {
                java.util.Arrays.fill(typed, '\0');
            }
        });
        if (dialog.showAndWait().orElse(cancelType) != okType || count[0] < 0) {
            return;
        }
        String modified;
        String size;
        try {
            modified = app.dateTime(Files.getLastModifiedTime(file.toPath()).toMillis());
            size = String.format(app.language(), "%.1f KB", Files.size(file.toPath()) / 1024.0);
        } catch (IOException e) {
            modified = "—";
            size = "—";
        }
        app.dialogs().info(app.text("verify.ok.header"), app.text(count[0] == 1 ? "verify.ok.body.one" : "verify.ok.body.other",
                file.getName(), count[0], modified, size));
    }

    /**
     * "Exportar CSV": aviso de que o arquivo sai SEM criptografia (com uma
     * caixa "Entendo" que precisa ser marcada), senha mestre, local do
     * arquivo — e, depois de gravar, a oferta de apagar o arquivo com
     * segurança (SecureDelete) quando a pessoa terminar de usá-lo.
     */
    void exportCsv() {
        if (app.entries().isEmpty()) {
            return;
        }
        Alert warn = new Alert(Alert.AlertType.WARNING);
        warn.setTitle(app.text("export.warn.title"));
        warn.setHeaderText(app.text("export.warn.header"));
        Label body = new Label(app.text("export.warn.content"));
        body.setWrapText(true);
        CheckBox understood = new CheckBox(app.text("export.warn.check"));
        understood.setWrapText(true);
        VBox content = new VBox(12, body, understood);
        content.setPrefWidth(460);
        warn.getDialogPane().setContent(content);
        app.styleDialog(warn);
        ButtonType go = new ButtonType(app.text("export.warn.continue"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        warn.getButtonTypes().setAll(cancel, go);
        Button goBtn = (Button) warn.getDialogPane().lookupButton(go);
        Dialogs.enterCancels(warn.getDialogPane(), go, cancel);
        goBtn.disableProperty().bind(understood.selectedProperty().not());
        if (warn.showAndWait().orElse(cancel) != go) {
            return;
        }
        if (!app.confirmMasterPassword(app.text("confirm.header.export"))) {
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle(app.text("export.chooser.title"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(app.text("import.chooser.filter"), "*.csv"));
        chooser.setInitialFileName("revolkov-export-"
                + LocalDate.now().format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE) + ".csv");
        File file = chooser.showSaveDialog(app.window());
        if (file == null) {
            return;
        }
        Path target = file.toPath();
        List<PasswordEntry> snapshot = new ArrayList<>(app.entries());
        try {
            Files.write(target, CsvExporter.toCsvBytes(snapshot));
        } catch (IOException | RuntimeException e) {
            AppLog.plain("falha ao gravar a exportação CSV", e);
            app.dialogs().error(app.text("export.error", String.valueOf(e.getMessage())));
            return;
        }
        AppLog.plain("exportação CSV gravada: " + snapshot.size() + " credenciais");
        app.status(app.text("export.done.status", snapshot.size()), true);
        offerSecureDelete(target, snapshot.size());
    }

    private void offerSecureDelete(Path file, int count) {
        Alert done = new Alert(Alert.AlertType.INFORMATION);
        done.setTitle(app.text("export.done.title"));
        done.setHeaderText(app.text(count == 1 ? "export.done.header.one" : "export.done.header.other", count));
        Dialogs.setWrappingContent(done, app.text("export.done.content", file.toString()));
        app.styleDialog(done);
        ButtonType shred = new ButtonType(app.text("export.shred"), ButtonBar.ButtonData.OTHER);
        ButtonType keep = new ButtonType(app.text("export.keep"), ButtonBar.ButtonData.OK_DONE);
        done.getButtonTypes().setAll(shred, keep);
        if (done.showAndWait().orElse(keep) != shred) {
            app.status(app.text("export.kept.status"), false);
            return;
        }
        try {
            SecureDelete.overwriteAndDelete(file);
            app.status(app.text("export.shredded"), true);
        } catch (IOException | RuntimeException e) {
            AppLog.plain("falha ao apagar com segurança a exportação CSV", e);
            app.dialogs().error(app.text("export.shred.error", String.valueOf(e.getMessage())));
        }
    }
}
