package com.revolkov.vault;

import com.revolkov.vault.service.AppLog;
import com.revolkov.vault.service.HelloUnlock;
import com.revolkov.vault.service.MasterPasswordPolicy;
import com.revolkov.vault.service.PasswordStorage;
import com.revolkov.vault.service.PasswordStrengthEvaluator;
import com.revolkov.vault.service.UserPreferences;
import com.revolkov.vault.service.VaultCrypto;
import javafx.event.ActionEvent;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.io.IOException;
import java.util.Optional;

/**
 * Janelas da senha mestre com o cofre já em uso ou sendo criado: criar uma
 * senha nova (com as regras e o medidor), confirmar a atual antes de algo
 * sensível (ver senha, backup, exportar) e trocar a senha mestre.
 */
final class MasterPasswordDialogs {

    private final AppContext app;

    MasterPasswordDialogs(AppContext app) {
        this.app = app;
    }

    /**
     * Janela da primeira execução: pede para o usuário criar uma senha mestre
     * (digitada duas vezes, para evitar erro de digitação). Devolve a senha
     * escolhida, ou null se o usuário fechar a janela sem cadastrar.
     */
    String askNewMasterPassword() {
        return askNewMasterPassword(null);
    }

    /**
     * restoreRequested != null: primeira execução — mostra também o botão
     * "Restaurar de um backup"; clicar nele fecha a janela, devolve null e
     * marca restoreRequested[0] = true.
     */
    String askNewMasterPassword(boolean[] restoreRequested) {
        // Dialog<String> é uma janela modal (trava o resto do app até fechar)
        // que devolve um valor do tipo String quando o usuário confirma.
        Dialog<String> dialog = new Dialog<>();
        dialog.setTitle(MainApp.APP_NAME + " - " + app.text("setup.title"));
        dialog.setHeaderText(app.text("setup.header"));
        app.styleDialog(dialog);

        PasswordField pass1 = new PasswordField();
        pass1.setPromptText(app.text("prompt.master"));
        PasswordField pass2 = new PasswordField();
        pass2.setPromptText(app.text("prompt.master.confirm"));
        Label error = new Label();
        error.getStyleClass().add("error-label");
        error.setWrapText(true);
        error.setMaxWidth(380);
        VBox content = new VBox(10, pass1, masterStrengthMeter(pass1), pass2, error,
                Widgets.screenReaderLabel(app.text("prompt.master"), pass1), Widgets.screenReaderLabel(app.text("prompt.master.confirm"), pass2));
        dialog.getDialogPane().setContent(content);

        ButtonType okType = new ButtonType(app.text("button.register"), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().add(okType);
        ButtonType restoreType = new ButtonType(app.text("setup.restore"), ButtonBar.ButtonData.LEFT);
        if (restoreRequested != null) {
            // Com dois botões, o X só fecha se houver um de "cancelar" (regra
            // do Dialog do JavaFX); sem ele, a janela inicial não fecharia.
            dialog.getDialogPane().getButtonTypes().addAll(restoreType,
                    new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE));
            Label restoreHint = new Label(app.text("setup.restore.hint"));
            restoreHint.setWrapText(true);
            restoreHint.setMaxWidth(380);
            restoreHint.getStyleClass().add("field-help");
            content.getChildren().add(restoreHint);
        }

        // Enter na 1ª senha vai para a confirmação; Enter na confirmação
        // dispara "Cadastrar".
        pass1.setOnAction(e -> pass2.requestFocus());
        pass2.setOnAction(e -> ((Button) dialog.getDialogPane().lookupButton(okType)).fire());

        // Isso aqui é o "truque" pra VALIDAR antes de deixar a janela fechar:
        // pegamos o botão real (Node) que representa okType e adicionamos um
        // "filtro" de evento. Se chamarmos event.consume(), o clique é
        // cancelado e a janela continua aberta — é assim que mostramos o erro
        // sem fechar o diálogo.
        Node okButton = dialog.getDialogPane().lookupButton(okType);
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            String p1 = pass1.getText();
            String p2 = pass2.getText();
            String problem = masterPolicyProblem(p1);
            if (problem != null) {
                error.setText(problem);
                event.consume();
            } else if (!p1.equals(p2)) {
                error.setText(app.text("error.master.mismatch"));
                event.consume();
            }
        });

        // resultConverter decide o que o showAndWait() vai devolver quando a
        // janela fechar, dependendo de qual botão foi clicado.
        dialog.setResultConverter(bt -> {
            if (bt == restoreType && restoreRequested != null) {
                restoreRequested[0] = true;
            }
            return bt == okType ? pass1.getText() : null;
        });
        Optional<String> result = dialog.showAndWait(); // bloqueia até o usuário fechar a janela
        return result.orElse(null);
    }

    /**
     * Regras para uma senha mestre NOVA (MasterPasswordPolicy): devolve o
     * erro traduzido, ou null se ela pode ser usada. Abrir um cofre existente
     * nunca passa por aqui — senhas antigas curtas continuam valendo.
     */
    private String masterPolicyProblem(String candidate) {
        return switch (MasterPasswordPolicy.check(candidate)) {
            case OK -> null;
            case EMPTY -> app.text("error.master.empty");
            case TOO_SHORT -> app.text("error.master.short", MasterPasswordPolicy.MIN_LENGTH);
            case COMMON -> app.text("error.master.common");
            case TOO_WEAK -> app.text("error.master.weak");
        };
    }

    /**
     * Medidor ao vivo para os diálogos de senha mestre nova: barra + nível +
     * a regra ("mínimo de 12 caracteres, nada comum"). Não guarda a senha em
     * lugar nenhum — só lê o campo a cada tecla.
     */
    private Region masterStrengthMeter(PasswordField field) {
        ProgressBar bar = new ProgressBar(0);
        bar.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(bar, Priority.ALWAYS);
        Label level = new Label();
        level.setMinWidth(90);
        Label rule = new Label(app.text("master.rule", MasterPasswordPolicy.MIN_LENGTH));
        rule.setWrapText(true);
        rule.setMaxWidth(380);
        rule.getStyleClass().add("field-help");
        Runnable refresh = () -> {
            PasswordStrengthEvaluator.Result r = app.strengthEvaluator().evaluate(field.getText());
            bar.setProgress(r.fraction());
            bar.setStyle("-fx-accent: " + r.color() + ";");
            level.setText(CredentialForm.strengthLevelText(app, r.level()));
            level.setStyle("-fx-text-fill: " + r.color() + ";");
        };
        field.textProperty().addListener((o, a, b) -> refresh.run());
        refresh.run();
        HBox row = new HBox(10, bar, level);
        row.setAlignment(Pos.CENTER_LEFT);
        return new VBox(4, row, rule);
    }

    /**
     * "Trocar senha mestre" (página Segurança): senha atual + nova duas
     * vezes, com as mesmas regras da criação. Reembrulha a MESMA chave do
     * cofre (PasswordStorage.changeMasterPassword): credenciais e frase de
     * recuperação ficam como estão. A tela avisa que backups .rvkv JÁ feitos
     * continuam abrindo com a senha ANTIGA e oferece fazer um backup novo.
     */
    void onChangeMasterPassword() {
        if (app.storage() == null) {
            return;
        }
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(app.text("security.changepw.title"));
        dialog.setHeaderText(app.text("security.changepw.title"));
        app.styleDialog(dialog);

        PasswordField current = new PasswordField();
        current.setPromptText(app.text("security.changepw.current"));
        PasswordField pass1 = new PasswordField();
        pass1.setPromptText(app.text("security.changepw.new"));
        PasswordField pass2 = new PasswordField();
        pass2.setPromptText(app.text("security.changepw.confirm"));
        Label backupWarning = new Label(app.text("security.changepw.backup.warning"));
        backupWarning.setWrapText(true);
        backupWarning.setMaxWidth(380);
        backupWarning.getStyleClass().add("changepw-warning");
        Label error = new Label();
        error.getStyleClass().add("error-label");
        error.setWrapText(true);
        error.setMaxWidth(380);
        VBox content = new VBox(10, current, pass1, masterStrengthMeter(pass1), pass2, backupWarning, error,
                Widgets.screenReaderLabel(app.text("security.changepw.current"), current),
                Widgets.screenReaderLabel(app.text("security.changepw.new"), pass1),
                Widgets.screenReaderLabel(app.text("security.changepw.confirm"), pass2));
        dialog.getDialogPane().setContent(content);

        ButtonType okType = new ButtonType(app.text("security.changepw.action"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);
        Node okButton = dialog.getDialogPane().lookupButton(okType);
        current.setOnAction(e -> pass1.requestFocus());
        pass1.setOnAction(e -> pass2.requestFocus());
        pass2.setOnAction(e -> ((Button) okButton).fire());

        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            String p1 = pass1.getText();
            String problem = masterPolicyProblem(p1);
            if (problem != null) {
                error.setText(problem);
                event.consume();
                return;
            }
            if (!p1.equals(pass2.getText())) {
                error.setText(app.text("error.master.mismatch"));
                event.consume();
                return;
            }
            char[] typedCurrent = current.getText().toCharArray();
            char[] typedNew = p1.toCharArray();
            try {
                if (app.storage().matchesPassword(typedNew)) {
                    error.setText(app.text("security.changepw.same"));
                    event.consume();
                    return;
                }
                app.storage().changeMasterPassword(typedCurrent, typedNew);
                AppLog.plain("senha mestre trocada");
            } catch (VaultCrypto.WrongPasswordException ex) {
                error.setText(app.text("error.master.wrong"));
                event.consume();
            } catch (IOException ex) {
                AppLog.vault("troca de senha mestre não gravada", ex);
                error.setText(app.text("security.changepw.failed"));
                event.consume();
            } finally {
                java.util.Arrays.fill(typedCurrent, '\0');
                java.util.Arrays.fill(typedNew, '\0');
            }
        });

        Optional<ButtonType> result = dialog.showAndWait();
        // Os campos guardam a senha como String (imutável, não dá para zerar);
        // limpar tira ao menos a referência dos controles.
        current.clear();
        pass1.clear();
        pass2.clear();
        if (result.isEmpty() || result.get() != okType) {
            return;
        }
        UserPreferences.markBackupPendingIfNeeded();
        // A senha mestre mudou (talvez porque alguém a descobriu): o atalho do
        // Windows Hello, que abre a MESMA chave do cofre, é desligado junto.
        boolean helloWasOn = HelloUnlock.isEnabled();
        if (helloWasOn) {
            HelloUnlock.disable(app.hello());
        }
        // Pelo mesmo motivo, as extensões de navegador pareadas saem: pareie de novo.
        boolean bridgeRevoked = app.browserPairings().revokeAll();
        // Com o backup automático ligado, a cópia mais nova da pasta passa a
        // ser uma que abre com a senha NOVA — sem esperar o próximo bloqueio.
        String autoNote = new BackupActions(app).afterAccessChange();
        Alert done = new Alert(Alert.AlertType.CONFIRMATION);
        app.styleDialog(done);
        done.setTitle(app.text("security.changepw.title"));
        done.setHeaderText(app.text("security.changepw.done.header"));
        Dialogs.setWrappingContent(done, app.text("security.changepw.done.body") + (autoNote.isEmpty() ? "" : "\n\n" + autoNote)
                + (helloWasOn ? "\n\n" + app.text("hello.disabled.changepw") : "")
                + (bridgeRevoked ? "\n\n" + app.text("bridge.revoked.changepw") : ""));
        ButtonType backupNow = new ButtonType(app.text("security.changepw.backup.now"), ButtonBar.ButtonData.OK_DONE);
        ButtonType later = new ButtonType(app.text("security.changepw.backup.later"), ButtonBar.ButtonData.CANCEL_CLOSE);
        done.getButtonTypes().setAll(backupNow, later);
        if (done.showAndWait().orElse(later) == backupNow) {
            new BackupActions(app).createBackup();
        }
    }

    /**
     * Mostra a janela "digite a senha mestre" pedida antes de algo sensível
     * (revelar ou copiar uma senha, criar backup, exportar...). O cabeçalho
     * diz para que é ({@code header}, já traduzido). Devolve true só se a
     * senha digitada bater com a cadastrada.
     *
     * Sim, isso é redundante com o desbloqueio da abertura — e é de propósito:
     * protege o caso de o app ficar aberto e sem supervisão, para que ninguém
     * consiga ver as senhas apenas clicando em "Ver senha".
     */
    boolean askMasterPassword(String header) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(app.text("confirm.title"));
        dialog.setHeaderText(header);
        app.styleDialog(dialog);

        PasswordField field = new PasswordField();
        field.setPromptText(app.text("prompt.master"));
        Label error = new Label();
        error.getStyleClass().add("error-label");
        VBox content = new VBox(10, field, error, Widgets.screenReaderLabel(app.text("prompt.master"), field));
        dialog.getDialogPane().setContent(content);

        ButtonType okType = new ButtonType(app.text("button.confirm"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);

        // Mesmo truque do askNewMasterPassword(): se a senha estiver errada,
        // consumimos o evento e a janela continua aberta mostrando o erro.
        Node okButton = dialog.getDialogPane().lookupButton(okType);
        field.setOnAction(e -> ((Button) okButton).fire()); // Enter confirma
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            char[] typed = field.getText().toCharArray();
            try {
                // Compara com a chave que abriu o cofre, em vez de conferir
                // contra um hash guardado à parte (o antigo master.key).
                if (!app.storage().matchesPassword(typed)) {
                    error.setText(app.text("error.master.wrong"));
                    event.consume();
                }
            } finally {
                java.util.Arrays.fill(typed, '\0');
            }
        });

        Optional<ButtonType> result = dialog.showAndWait();
        return result.isPresent() && result.get() == okType;
    }
}
