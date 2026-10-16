package com.revolkov.vault;

import com.revolkov.vault.service.AppLog;
import com.revolkov.vault.service.HelloUnlock;
import com.revolkov.vault.service.MasterPasswordService;
import com.revolkov.vault.service.PasswordStorage;
import com.revolkov.vault.service.RecoveryPhrase;
import com.revolkov.vault.service.UnlockThrottle;
import com.revolkov.vault.service.UserPreferences;
import com.revolkov.vault.service.VaultCrypto;
import com.revolkov.vault.service.VaultReset;
import com.revolkov.vault.ui.UnlockPane;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.Separator;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.util.Duration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Como o cofre chega a ficar aberto: primeira execução (criar senha mestre ou
 * restaurar um backup), atualização da versão antiga (master.key +
 * passwords.txt), desbloqueio normal, recuperação pela frase e a redefinição
 * agendada para quem perdeu a senha mestre. Quem guarda o cofre aberto é o
 * MainApp (app.setStorage); aqui só se decide se e como ele abre.
 */
final class VaultOpening {

    private final AppContext app;
    private final MasterPasswordDialogs masterDialogs;
    // Só para o caminho LEGADO (master.key da versão antiga); ver setUpVault.
    private final MasterPasswordService masterPasswordService = new MasterPasswordService();

    VaultOpening(AppContext app, MasterPasswordDialogs masterDialogs) {
        this.app = app;
        this.masterDialogs = masterDialogs;
    }

    /**
     * Prepara o cofre antes da tela principal aparecer. Existem três caminhos:
     *
     * 1. PRIMEIRA EXECUÇÃO (não há senha mestre cadastrada):
     *    pede para criar uma senha mestre e cria um cofre criptografado vazio.
     *
     * 2. ATUALIZAÇÃO DA VERSÃO ANTIGA (existe senha mestre, mas ainda não
     *    existe cofre criptografado): pede a senha e converte o antigo
     *    passwords.txt em texto puro para o novo formato criptografado.
     *
     * 3. USO NORMAL (cofre criptografado já existe): pede a senha mestre e
     *    desbloqueia o cofre.
     *
     * Devolve false se o usuário fechar/cancelar a janela — nesse caso o app
     * simplesmente não abre.
     */
    boolean setUpVault() {
        // Reset de cofre agendado (ver VaultReset): alguém que perdeu a senha
        // mestre pediu, com 72h de carência, para começar do zero. Isto roda
        // ANTES do desbloqueio: se a carência venceu, o cofre é movido para a
        // quarentena aqui e o fluxo cai no "criar senha mestre nova"; se ainda
        // está na carência, oferecemos cancelar (para quem lembrou a senha).
        VaultReset.Pending pendingReset = VaultReset.check();
        if (pendingReset.present()) {
            if (pendingReset.due()) {
                executeScheduledReset();
            } else if (!keepScheduledReset(pendingReset.scheduledAt())) {
                VaultReset.cancel();
            }
        }

        // Caminho 1 (normal): o cofre criptografado existe. Quem valida a senha
        // é o PRÓPRIO cofre — se a chave derivada estiver errada, a tag do
        // AES-GCM não confere e o unlock falha. Era isso que o master.key fazia
        // antes, de forma redundante e com um algoritmo mais fraco.
        if (PasswordStorage.vaultExists()) {
            if (!unlockExistingVault()) {
                return false;
            }
            warnIfOpenedFromBackup();
            // O master.key não é mais usado para nada. Enquanto existisse, ele
            // seria o elo fraco: um atacante atacaria o hash dele (PBKDF2) em
            // vez do cofre (Argon2id), e descobrir a senha por ali abriria o
            // cofre do mesmo jeito.
            masterPasswordService.deleteKeyFile();
            // Cofre que já existia antes da frase de recuperação existir: se
            // nunca foi oferecida, oferece agora (ver o método).
            offerRecoveryPhraseRetrofitIfNeeded();
            return true;
        }

        // Caminho 2: versão antiga do app, em que existia master.key e as
        // credenciais ficavam em passwords.txt, em texto puro. Aqui o master.key
        // ainda é a única forma de conferir a senha antes de criar o cofre.
        if (masterPasswordService.isRegistered()) {
            String password = askLegacyMasterPassword();
            if (password == null) {
                return false;
            }
            // createNew() importa o passwords.txt e apaga o arquivo antigo.
            if (!createVault(password)) {
                return false;
            }
            masterPasswordService.deleteKeyFile();
            return offerRecoveryPhraseOnCreation();
        }

        // Caminho 3: primeira execução nesta máquina. Além de criar uma
        // senha mestre, dá para começar de um backup (.rvkv) — computador
        // novo, Windows reinstalado. Desistir da restauração volta para cá.
        while (true) {
            boolean[] wantsRestore = {false};
            String newPassword = masterDialogs.askNewMasterPassword(wantsRestore);
            if (wantsRestore[0]) {
                if (restoreOnFirstRun()) {
                    return true;
                }
                continue;
            }
            if (newPassword == null) {
                return false;
            }
            if (!createVault(newPassword)) {
                return false;
            }
            return offerRecoveryPhraseOnCreation();
        }
    }

    /**
     * "Restaurar de um backup" na primeira execução: escolhe o .rvkv, confere
     * com a senha mestre DO BACKUP e grava como o cofre desta máquina
     * (PasswordStorage.restoreFromBackup — com a pasta vazia não há nada a
     * preservar; se falhar, nenhum vault.dat fica para trás). Devolve true se
     * o cofre ficou pronto; false se a pessoa desistiu (volta à tela inicial).
     */
    private boolean restoreOnFirstRun() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(app.text("restore.chooser.title"));
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(app.text("backup.chooser.filter"), "*.rvkv"));
        File arquivo = chooser.showOpenDialog(null); // a janela principal ainda não existe
        if (arquivo == null) {
            return false;
        }
        PasswordStorage restaurado = new BackupActions(app).askRestorePassword(arquivo, false);
        if (restaurado == null) {
            return false;
        }
        app.setStorage(restaurado);
        AppLog.plain("cofre criado a partir de um backup na primeira execução");
        // Mesmo tratamento do caminho normal: se esta máquina nunca ofereceu
        // a frase de recuperação e o backup não tem uma, oferece agora.
        offerRecoveryPhraseRetrofitIfNeeded();
        return true;
    }

    /**
     * Cria o cofre (createNew) e trata as falhas com mensagem traduzida. Se o
     * passwords.txt antigo não puder ser lido, NADA é criado e ele fica
     * intacto no disco — o app encerra para a pessoa poder resolver (ou
     * mover o arquivo) antes de tentar de novo, sem perder as credenciais.
     */
    private boolean createVault(String password) {
        try {
            app.setStorage(PasswordStorage.createNew(password.toCharArray()));
            return true;
        } catch (PasswordStorage.LegacyImportException e) {
            AppLog.plain("passwords.txt antigo não pôde ser lido; mantido intacto", e);
            app.dialogs().error(app.text("error.legacy.import", e.file().toString(), String.valueOf(e.getMessage())));
        } catch (IOException | RuntimeException e) {
            AppLog.plain("falha ao criar o cofre", e);
            app.dialogs().error(app.text("error.vault.create", String.valueOf(e.getMessage())));
        }
        return false;
    }

    /**
     * Logo que um cofre é criado (primeira execução ou upgrade da versão
     * antiga), gera a frase de recuperação já de cara e mostra a tela que
     * obriga a pessoa a parar 5 segundos e marcar "eu guardei isso" antes de
     * seguir — ver new RecoveryPhraseScreen(app).showRecoveryPhraseScreen(). Se a janela for fechada sem
     * concluir, a frase já ficou gravada no cofre mesmo assim (inofensivo:
     * ninguém sabe as palavras), mas esta execução do app é encerrada, como
     * as outras etapas de preparação do cofre.
     */
    private boolean offerRecoveryPhraseOnCreation() {
        List<String> phrase = app.storage().generateRecoveryPhrase();
        UserPreferences.markRecoveryPhraseOffered();
        return new RecoveryPhraseScreen(app).showRecoveryPhraseScreen(phrase);
    }

    /**
     * Para cofres que já existiam ANTES desta funcionalidade: a primeira vez
     * que um deles abre depois da atualização, ele nunca passou pela tela da
     * frase — diferente de um cofre criado agora, que já ganha a dele na hora
     * (ver offerRecoveryPhraseOnCreation). UserPreferences.hasOfferedRecoveryPhrase()
     * é exatamente essa verificação: "esta máquina já ofereceu a frase
     * alguma vez?" — se nunca, gera uma e mostra a mesma tela aqui.
     *
     * Diferente da criação, aqui NÃO trava a execução do app se a pessoa
     * fechar sem concluir: o cofre já está normalmente desbloqueado e
     * utilizável, então fechar a tela só significa "deixa pra lá por
     * enquanto" — ela continua disponível a qualquer momento na página
     * Segurança.
     */
    void offerRecoveryPhraseRetrofitIfNeeded() {
        if (app.storage() == null || app.storage().hasRecoveryPhrase() || UserPreferences.hasOfferedRecoveryPhrase()) {
            return;
        }
        List<String> phrase = app.storage().generateRecoveryPhrase();
        UserPreferences.markRecoveryPhraseOffered();
        new RecoveryPhraseScreen(app).showRecoveryPhraseScreen(phrase); // resultado ignorado de propósito — ver acima
    }

    /**
     * Fluxo "Tenho minha frase de recuperação" (link na tela de desbloqueio):
     * pede as 10 palavras, tenta destravar por elas e, se der certo, pede uma
     * senha mestre nova pra concluir — sem a senha nova, o cofre recuperado
     * ainda não tem como ser usado (ver PasswordStorage.RecoveredVault).
     *
     * Devolve true se o cofre ficou pronto pra uso (app.storage() setado).
     */
    private boolean onRecoverWithPhrase() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(MainApp.APP_NAME + " - " + app.text("recovery.unlock.title"));
        dialog.setHeaderText(app.text("recovery.unlock.header"));
        app.styleDialog(dialog);

        TextArea phraseField = new TextArea();
        phraseField.setPromptText(app.text("recovery.unlock.prompt"));
        phraseField.setWrapText(true);
        phraseField.setPrefRowCount(2);
        Label error = new Label();
        error.getStyleClass().add("error-label");
        dialog.getDialogPane().setContent(new VBox(10, phraseField, error,
                Widgets.screenReaderLabel(app.text("recovery.unlock.field"), phraseField)));

        ButtonType okType = new ButtonType(app.text("recovery.unlock.button"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);

        // Array de 1 posição só pra poder preencher dentro da lambda abaixo
        // (variável capturada precisa ser efetivamente final).
        PasswordStorage.RecoveredVault[] recoveredHolder = new PasswordStorage.RecoveredVault[1];
        Node okButton = dialog.getDialogPane().lookupButton(okType);
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            List<String> typedWords = RecoveryPhrase.parse(phraseField.getText());
            if (typedWords.size() != RecoveryPhrase.WORD_COUNT) {
                error.setText(app.text("recovery.unlock.wordcount", RecoveryPhrase.WORD_COUNT));
                event.consume();
                return;
            }
            try {
                recoveredHolder[0] = PasswordStorage.unlockWithRecoveryPhrase(typedWords);
            } catch (VaultCrypto.WrongPasswordException e) {
                error.setText(app.text("recovery.unlock.wrong"));
                event.consume();
            } catch (PasswordStorage.VaultFileException e) {
                AppLog.vault("cofre não pôde ser lido na recuperação", e);
                error.setText(app.vaultFileErrorText(e));
                event.consume();
            }
        });

        Optional<ButtonType> result = dialog.showAndWait();
        if (result.isEmpty() || result.get() != okType || recoveredHolder[0] == null) {
            return false;
        }

        PasswordStorage.RecoveredVault recovered = recoveredHolder[0];
        int count = recovered.peekEntries().size();
        app.dialogs().info(app.text("recovery.unlock.title"), app.text(count == 1 ? "recovery.found.one" : "recovery.found.other", count));

        while (true) {
            String newPassword = masterDialogs.askNewMasterPassword();
            if (newPassword == null) {
                return false; // recuperou, mas desistiu da senha nova: não entra no cofre agora
            }
            char[] typed = newPassword.toCharArray();
            try {
                app.setStorage(recovered.finishWithNewMasterPassword(typed));
                // Quem abriu pela frase trocou a senha mestre: o atalho do Hello
                // (de antes) não deve continuar valendo, nem as extensões pareadas.
                HelloUnlock.disable(app.hello());
                app.browserPairings().revokeAll();
                return true;
            } catch (IOException | RuntimeException e) {
                // A senha nova não foi gravada: o arquivo do cofre está como
                // antes e a frase continua abrindo. Pode tentar de novo.
                AppLog.plain("senha mestre nova não pôde ser gravada na recuperação pela frase", e);
                if (!retryFinishRecovery(e)) {
                    return false;
                }
            } finally {
                java.util.Arrays.fill(typed, '\0');
            }
        }
    }

    /** "A nova senha mestre não foi gravada": true = escolher a senha de novo; false = desistir. */
    private boolean retryFinishRecovery(Exception e) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle(MainApp.APP_NAME + " - " + app.text("recovery.unlock.title"));
        alert.setHeaderText(app.text("recovery.finish.failed.header"));
        Dialogs.setWrappingContent(alert, app.text("recovery.finish.failed.content", String.valueOf(e.getMessage())));
        app.styleDialog(alert);
        ButtonType retry = new ButtonType(app.text("recovery.finish.retry"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(retry, cancel);
        return alert.showAndWait().orElse(cancel) == retry;
    }

    /**
     * A carência do reset venceu: move o cofre para a quarentena e avisa onde
     * os dados ficaram. Depois disto o cofre não existe mais, e o setUpVault()
     * segue para o fluxo de "criar senha mestre nova".
     */
    private void executeScheduledReset() {
        try {
            Path quarantine = VaultReset.executeQuarantine();
            HelloUnlock.disable(app.hello()); // o cofre antigo saiu: o atalho dele também
            AppLog.plain("cofre movido para a quarentena por reset agendado (senha mestre perdida)");
            Alert alert = new Alert(Alert.AlertType.INFORMATION);
            alert.setTitle(app.text("reset.done.title"));
            alert.setHeaderText(app.text("reset.done.header"));
            Dialogs.setWrappingContent(alert, app.text("reset.done.content", quarantine.toString()));
            app.styleDialog(alert);
            alert.showAndWait();
        } catch (IOException e) {
            // Não conseguiu mover algum arquivo (bloqueado, permissão): o
            // marcador continua e a próxima abertura tenta de novo.
            AppLog.plain("falha ao mover o cofre para a quarentena no reset", e);
            app.dialogs().error(app.text("reset.failed", e.getMessage()));
        }
    }

    /**
     * Diálogo mostrado na abertura enquanto há um reset AGENDADO mas ainda
     * dentro da carência. Devolve true para MANTER o reset, false para
     * cancelá-lo (quem lembrou a senha mestre).
     */
    private boolean keepScheduledReset(Instant scheduledAt) {
        Alert alert = new Alert(Alert.AlertType.WARNING);
        alert.setTitle(app.text("reset.pending.title"));
        alert.setHeaderText(app.text("reset.pending.header", VaultReset.formatWhen(scheduledAt)));
        Dialogs.setWrappingContent(alert, app.text("reset.pending.content"));
        app.styleDialog(alert);

        ButtonType keepType = new ButtonType(app.text("reset.pending.keep"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(app.text("reset.pending.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(cancelType, keepType);

        Optional<ButtonType> result = alert.showAndWait();
        // Fechar no X (result vazio) = cancelar o reset: sempre a favor de
        // quem ainda tem os dados.
        return result.isPresent() && result.get() == keepType;
    }

    /**
     * Confirmação para AGENDAR o reset: aviso do que será apagado + digitar a
     * frase de confirmação. Devolve true só se o usuário digitou a frase certa
     * e confirmou.
     */
    private enum ResetChoice { RESET, USE_PHRASE, CANCEL }

    /**
     * Confirmação do reset. Antes de tudo, compara as duas saídas para quem
     * esqueceu a senha mestre — recuperar pela frase MANTÉM as senhas;
     * redefinir APAGA — e, se este cofre tem uma frase configurada, oferece
     * usá-la ali mesmo (é o momento em que alguém pode escolher errado).
     */
    private ResetChoice confirmScheduleReset() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(app.text("reset.confirm.title"));
        dialog.setHeaderText(app.text("reset.confirm.header"));
        app.styleDialog(dialog);
        boolean hasPhrase = PasswordStorage.vaultFileHasRecoveryPhrase();

        Label compare = new Label(app.text("reset.confirm.compare"));
        compare.setWrapText(true);
        compare.setMaxWidth(420);
        Label phraseNote = new Label(app.text(hasPhrase ? "reset.confirm.has.phrase" : "reset.confirm.no.phrase"));
        phraseNote.setWrapText(true);
        phraseNote.setMaxWidth(420);
        phraseNote.getStyleClass().add(hasPhrase ? "changepw-warning" : "field-help");

        String phrase = app.text("reset.confirm.phrase");
        Label prompt = new Label(app.text("reset.confirm.prompt", phrase));
        prompt.setWrapText(true);
        prompt.setMaxWidth(360);
        TextField confirmField = new TextField();
        confirmField.setPromptText(phrase);
        prompt.setLabelFor(confirmField);
        Label error = new Label();
        error.getStyleClass().add("error-label");
        dialog.getDialogPane().setContent(new VBox(10, compare, phraseNote, new Separator(), prompt, confirmField, error));

        ButtonType okType = new ButtonType(app.text("reset.confirm.button"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        ButtonType phraseType = new ButtonType(app.text("reset.confirm.use.phrase"), ButtonBar.ButtonData.LEFT);
        if (hasPhrase) {
            dialog.getDialogPane().getButtonTypes().add(phraseType);
        }
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);

        Node okButton = dialog.getDialogPane().lookupButton(okType);
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            if (!confirmField.getText().trim().equalsIgnoreCase(phrase)) {
                error.setText(app.text("reset.confirm.mismatch", phrase));
                event.consume();
            }
        });

        ButtonType result = dialog.showAndWait().orElse(cancelType);
        if (result == okType) {
            return ResetChoice.RESET;
        }
        return result == phraseType ? ResetChoice.USE_PHRASE : ResetChoice.CANCEL;
    }

    /** Aviso "reset agendado para tal data" logo depois de agendar. */
    private void showResetScheduled(Instant scheduledAt) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle(app.text("reset.scheduled.title"));
        alert.setHeaderText(app.text("reset.scheduled.header", VaultReset.formatWhen(scheduledAt)));
        Dialogs.setWrappingContent(alert, app.text("reset.scheduled.content"));
        app.styleDialog(alert);
        alert.showAndWait();
    }

    /**
     * Janela de desbloqueio: tenta abrir o cofre com a senha digitada.
     *
     * Diferente da versão anterior, aqui não há conferência contra um hash
     * guardado à parte — a tentativa de abrir o cofre É a conferência. Se
     * der certo, o app.storage() já fica pronto para uso; se a senha estiver
     * errada, o evento é consumido e a janela continua aberta.
     *
     * É também neste ponto que um cofre em formato antigo é convertido para
     * o Argon2id (ver PasswordStorage.unlock), então a primeira abertura
     * depois da atualização demora alguns instantes a mais.
     */
    boolean unlockExistingVault() {
        UnlockThrottle throttle = new UnlockThrottle();
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(MainApp.APP_NAME);
        dialog.setHeaderText(null);
        dialog.getDialogPane().getStyleClass().add("unlock-dialog");
        app.styleDialog(dialog);
        UnlockPane view = new UnlockPane(k -> app.text(k));
        dialog.getDialogPane().setContent(view);

        // A cancel button type is required for native X/Escape dismissal.
        // Its node stays hidden: the only visible primary action is in the view.
        ButtonType cancelType = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().add(cancelType);
        Node cancelButton = dialog.getDialogPane().lookupButton(cancelType);
        cancelButton.setVisible(false);
        cancelButton.setManaged(false);
        Node buttonBar = dialog.getDialogPane().lookup(".button-bar");
        if (buttonBar != null) {
            buttonBar.setVisible(false);
            buttonBar.setManaged(false);
        }
        dialog.setOnCloseRequest(e -> {
            // Unlock may migrate an old file. Wait for that operation to finish.
            if (view.isBusy()) {
                e.consume();
            }
        });
        dialog.getDialogPane().getScene().getWindow().addEventFilter(
                javafx.stage.WindowEvent.WINDOW_CLOSE_REQUEST, e -> {
                    if (view.isBusy()) {
                        e.consume();
                    }
                });
        dialog.getDialogPane().addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                dialog.close();
                e.consume();
            }
        });
        view.recoveryLink().setOnAction(e -> {
            if (onRecoverWithPhrase()) {
                dialog.close();
            }
        });
        view.helpLink().setOnAction(e -> {
            ResetChoice choice = showUnlockHelp(dialog);
            if (choice == ResetChoice.USE_PHRASE && onRecoverWithPhrase()) {
                dialog.close();
            } else if (choice == ResetChoice.RESET) {
                ResetChoice confirmation = confirmScheduleReset();
                if (confirmation == ResetChoice.USE_PHRASE && onRecoverWithPhrase()) {
                    dialog.close();
                } else if (confirmation == ResetChoice.RESET) {
                    Instant when = VaultReset.schedule();
                    showResetScheduled(when);
                    dialog.close();
                }
            }
        });

        Timeline countdown = new Timeline();
        countdown.setCycleCount(Animation.INDEFINITE);
        Runnable atualizarEstado = () -> {
            long faltando = throttle.remainingBlockSeconds();
            boolean travado = faltando > 0;
            view.setThrottled(travado);
            if (travado) {
                view.setFeedback(app.text("error.locked", UnlockThrottle.formatSeconds(faltando)));
            } else {
                countdown.stop();
                if (throttle.remainingAttempts() < UnlockThrottle.MAX_ATTEMPTS) {
                    view.setFeedback(app.text("error.master.wrong.attempts", throttle.remainingAttempts()));
                }
                view.focusPassword();
            }
        };
        countdown.getKeyFrames().add(new KeyFrame(Duration.seconds(1), e -> atualizarEstado.run()));
        atualizarEstado.run();
        if (throttle.isBlocked()) {
            countdown.play();
        }
        view.submitButton().setOnAction(event -> {
            if (view.isBusy() || throttle.isBlocked()) {
                atualizarEstado.run();
                return;
            }
            char[] typed = view.password();
            if (typed.length == 0) {
                view.setFeedback(app.text("error.master.empty"));
                view.focusPassword();
                return;
            }
            view.setFeedback("");
            view.setBusy(true);
            javafx.concurrent.Task<PasswordStorage> task = new javafx.concurrent.Task<>() {
                @Override
                protected PasswordStorage call() throws Exception {
                    try {
                        return PasswordStorage.unlock(typed);
                    } finally {
                        java.util.Arrays.fill(typed, '\0');
                    }
                }
            };
            task.setOnSucceeded(e -> {
                app.setStorage(task.getValue());
                HelloUnlock.recordMasterUnlock(task.getValue(), System.currentTimeMillis()); // renova o prazo do Hello
                throttle.registerSuccess();
                view.setBusy(false);
                dialog.close();
            });
            task.setOnFailed(e -> {
                view.setBusy(false);
                Throwable failure = task.getException();
                if (failure instanceof VaultCrypto.WrongPasswordException) {
                    view.clearPassword();
                    if (throttle.registerFailure() > 0) {
                        countdown.playFromStart();
                    }
                    atualizarEstado.run();
                } else if (failure instanceof PasswordStorage.VaultFileException fileFailure) {
                    AppLog.vault("cofre não pôde ser lido no desbloqueio", fileFailure);
                    view.setFeedback(app.vaultFileErrorText(fileFailure));
                    view.focusPassword();
                } else {
                    AppLog.vault("falha ao desbloquear o cofre", failure);
                    view.setFeedback(app.text("unlock.error.failed"));
                    view.focusPassword();
                }
            });
            Thread worker = new Thread(task, "vault-unlock");
            worker.setDaemon(true);
            worker.start();
        });
        // Windows Hello: botão quando está ligado e disponível; dentro do prazo
        // de 7 dias, a janela do Hello já abre sozinha ao mostrar o desbloqueio.
        boolean helloOn = HelloUnlock.isEnabled() && app.hello().available();
        boolean helloExpired = helloOn && HelloUnlock.expired(System.currentTimeMillis());
        view.showHello(helloOn && !helloExpired);
        if (helloExpired) {
            view.setFeedback(app.text("hello.unlock.expired"));
        }
        Runnable tryHello = () -> {
            if (view.isBusy() || throttle.isBlocked()) {
                return;
            }
            view.setFeedback("");
            view.setBusy(true);
            javafx.concurrent.Task<PasswordStorage> helloTask = new javafx.concurrent.Task<>() {
                @Override
                protected PasswordStorage call() throws Exception {
                    return HelloUnlock.unlock(app.hello(), System.currentTimeMillis());
                }
            };
            helloTask.setOnSucceeded(e -> {
                app.setStorage(helloTask.getValue());
                view.setBusy(false);
                dialog.close();
            });
            helloTask.setOnFailed(e -> {
                view.setBusy(false);
                Throwable failure = helloTask.getException();
                if (failure instanceof HelloUnlock.ExpiredException) {
                    view.showHello(false);
                    view.setFeedback(app.text("hello.unlock.expired"));
                } else if (failure instanceof HelloUnlock.InvalidException) {
                    AppLog.plain("desbloqueio pelo Windows Hello desligado: não abre o cofre atual");
                    view.showHello(false);
                    view.setFeedback(app.text("hello.unlock.invalid"));
                } else if (failure instanceof HelloUnlock.HelloException he
                        && he.reason() == HelloUnlock.HelloException.Reason.CANCELED) {
                    view.setFeedback(app.text("hello.unlock.canceled"));
                } else if (failure instanceof PasswordStorage.VaultFileException fileFailure) {
                    AppLog.vault("cofre não pôde ser lido no desbloqueio pelo Windows Hello", fileFailure);
                    view.setFeedback(app.vaultFileErrorText(fileFailure));
                } else {
                    AppLog.plain("Windows Hello não desbloqueou o cofre", failure);
                    view.setFeedback(app.text("hello.unlock.failed"));
                }
                view.focusPassword();
            });
            Thread worker = new Thread(helloTask, "vault-unlock-hello");
            worker.setDaemon(true);
            worker.start();
        };
        view.helloButton().setOnAction(e -> tryHello.run());
        dialog.setOnShown(e -> {
            view.focusPassword();
            if (helloOn && !helloExpired) {
                javafx.application.Platform.runLater(tryHello);
            }
        });
        try {
            dialog.showAndWait();
        } finally {
            countdown.stop();
            view.clearPassword();
        }
        return app.storage() != null;
    }

    /** Explain recovery first; resetting still requires the existing confirmation. */
    private ResetChoice showUnlockHelp(Dialog<?> unlockDialog) {
        Dialog<ButtonType> help = new Dialog<>();
        help.initOwner(unlockDialog.getDialogPane().getScene().getWindow());
        help.setTitle(app.text("unlock.help"));
        help.setHeaderText(app.text("unlock.help.title"));
        app.styleDialog(help);
        Label recovery = new Label(app.text("unlock.help.recovery"));
        Label reset = new Label(app.text("unlock.help.reset"));
        for (Label label : new Label[]{recovery, reset}) {
            label.setWrapText(true);
            label.setMaxWidth(400);
        }
        VBox content = new VBox(16, recovery, reset);
        content.getStyleClass().add("unlock-help-content");
        help.getDialogPane().setContent(content);
        ButtonType phraseType = new ButtonType(app.text("unlock.recovery"), ButtonBar.ButtonData.LEFT);
        ButtonType resetType = new ButtonType(app.text("unlock.help.reset.action"), ButtonBar.ButtonData.OTHER);
        ButtonType backType = new ButtonType(app.text("unlock.help.back"), ButtonBar.ButtonData.CANCEL_CLOSE);
        help.getDialogPane().getButtonTypes().addAll(phraseType, resetType, backType);
        ButtonType result = help.showAndWait().orElse(backType);
        if (result == phraseType) {
            return ResetChoice.USE_PHRASE;
        }
        return result == resetType ? ResetChoice.RESET : ResetChoice.CANCEL;
    }

    /**
     * Janela mostrada toda vez que o app abre (a partir da segunda execução):
     * pede a senha mestre no caminho LEGADO: quando ainda existe master.key
     * mas o cofre criptografado não foi criado (usuário vindo de uma versão
     * bem antiga do app). Devolve a senha digitada, ou null se cancelar.
     *
     * Só aqui o master.key ainda é consultado, porque não existe cofre para
     * validar a senha. Logo depois disso ele é apagado.
     */
    private String askLegacyMasterPassword() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(MainApp.APP_NAME);
        dialog.setHeaderText(app.text("unlock.header"));
        app.styleDialog(dialog);

        PasswordField field = new PasswordField();
        field.setPromptText(app.text("prompt.master"));
        Label error = new Label();
        error.getStyleClass().add("error-label");
        VBox content = new VBox(10, field, error, Widgets.screenReaderLabel(app.text("prompt.master"), field));
        dialog.getDialogPane().setContent(content);

        ButtonType okType = new ButtonType(app.text("button.open"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);

        Node okButton = dialog.getDialogPane().lookupButton(okType);
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            if (!masterPasswordService.verify(field.getText())) {
                error.setText(app.text("error.master.wrong"));
                event.consume(); // cancela o clique: a janela continua aberta
            }
        });

        Optional<ButtonType> result = dialog.showAndWait();
        return (result.isPresent() && result.get() == okType) ? field.getText() : null;
    }

    /**
     * O vault.dat não abriu e o cofre veio do vault.bak (cópia da gravação
     * anterior): avisa que a última alteração pode faltar. Usado na abertura
     * do app e em todo desbloqueio depois de um bloqueio.
     */
    void warnIfOpenedFromBackup() {
        if (app.storage() != null && app.storage().wasOpenedFromBackup()) {
            AppLog.plain("vault.dat não abriu; cofre aberto a partir do vault.bak");
            app.dialogs().warning(app.text("vault.from.backup.header"), app.text("vault.from.backup.content"));
        }
    }
}
