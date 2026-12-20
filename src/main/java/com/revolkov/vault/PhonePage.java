package com.revolkov.vault;

import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.service.AppLog;
import com.revolkov.vault.service.PasswordStorage;
import com.revolkov.vault.service.VaultCrypto;
import com.revolkov.vault.service.VaultMerge;
import com.revolkov.vault.ui.AppIcons;
import javafx.event.ActionEvent;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Optional;

/**
 * Página "Celular": as duas direções da troca com o app do celular, sem rede.
 * <ul>
 *   <li>Enviar para o celular: QR codes na tela (PhoneTransferDialog);</li>
 *   <li>Trazer do celular: o celular gera um arquivo .rvkv cifrado, a pessoa
 *       passa pelo cabo USB e escolhe aqui (este PC não precisa de câmera).</li>
 * </ul>
 * Nos dois sentidos a regra é a do VaultMerge: só adiciona, nada é apagado
 * nem substituído.
 */
final class PhonePage {

    private final AppContext app;

    PhonePage(AppContext app) {
        this.app = app;
    }

    Region build() {
        VBox box = app.pageBody();
        box.getStyleClass().add("backup-page");
        box.getChildren().addAll(sendCard(), bringCard(), ruleNote());
        return box;
    }

    private Region sendCard() {
        Label title = new Label(app.text("phone.card.title"));
        title.getStyleClass().add("backup-card-title");
        Label desc = new Label(app.text("phone.card.desc"));
        desc.setWrapText(true);
        desc.getStyleClass().add("backup-desc");
        Button show = new Button(app.text("phone.card.action"));
        show.getStyleClass().add("button-primary");
        show.setMinWidth(Region.USE_PREF_SIZE);
        show.setDisable(app.entries().isEmpty());
        show.setOnAction(e -> new PhoneTransferDialog(app).show());
        VBox card = new VBox(12, BackupPage.actionRow(AppIcons.PHONE, new VBox(4, title, desc), show));
        card.getStyleClass().addAll("detail-card", "backup-card");
        return card;
    }

    private Region bringCard() {
        Label title = new Label(app.text("phone.bring.title"));
        title.getStyleClass().add("backup-card-title");
        Label desc = new Label(app.text("phone.bring.desc"));
        desc.setWrapText(true);
        desc.getStyleClass().add("backup-desc");
        Button choose = new Button(app.text("phone.bring.action"));
        choose.getStyleClass().add("button-secondary");
        choose.setMinWidth(Region.USE_PREF_SIZE);
        choose.setOnAction(e -> bringFromPhone());
        VBox card = new VBox(12, BackupPage.actionRow(AppIcons.SWAP, new VBox(4, title, desc), choose));
        card.getStyleClass().addAll("detail-card", "backup-card");
        return card;
    }

    /** O aviso que a pessoa pediu explícito: a troca só adiciona. */
    private Region ruleNote() {
        Node icon = AppIcons.icon(AppIcons.INFO, 18, "app-icon");
        Label text = new Label(app.text("phone.rule"));
        text.setWrapText(true);
        text.getStyleClass().add("leak-headline");
        text.setMinWidth(0);
        HBox row = new HBox(10, icon, text);
        row.setAlignment(Pos.TOP_LEFT);
        row.getStyleClass().add("leak-banner");
        return row;
    }

    private void bringFromPhone() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(app.text("phone.bring.chooser"));
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(app.text("backup.chooser.filter"), "*.rvkv"));
        File file = chooser.showOpenDialog(app.window());
        if (file == null) {
            return;
        }
        PasswordStorage.BackupCheck checked = askPhonePassword(file);
        if (checked == null) {
            return;
        }
        VaultMerge.Result r = VaultMerge.merge(List.copyOf(app.entries()), checked.entries(),
                app.text("phone.merge.suffix"));
        if (r.added() + r.keptBoth() > 0) {
            List<PasswordEntry> merged = r.entries();
            if (!app.persistActive(merged)) {
                return; // não gravou: o cofre continua como estava (o erro já foi mostrado)
            }
            app.replaceEntries(merged);
        }
        app.dialogs().info(app.text("phone.bring.done.header"),
                app.text("phone.bring.done.body", r.added(), r.keptBoth(), r.unchanged()));
    }

    /** Senha mestre do cofre DO CELULAR (é com ela que o arquivo foi cifrado). */
    private PasswordStorage.BackupCheck askPhonePassword(File file) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(app.text("phone.bring.title"));
        dialog.setHeaderText(app.text("phone.bring.password", file.getName()));
        app.styleDialog(dialog);

        PasswordField field = new PasswordField();
        field.setPromptText(app.text("prompt.master"));
        Label error = new Label();
        error.getStyleClass().add("error-label");
        error.setWrapText(true);
        dialog.getDialogPane().setContent(new VBox(10, field, error,
                Widgets.screenReaderLabel(app.text("prompt.master"), field)));

        ButtonType okType = new ButtonType(app.text("phone.bring.confirm"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);
        Node okButton = dialog.getDialogPane().lookupButton(okType);
        field.setOnAction(e -> ((Button) okButton).fire());

        PasswordStorage.BackupCheck[] result = {null};
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            char[] typed = field.getText().toCharArray();
            try {
                result[0] = PasswordStorage.inspectBackup(file.toPath(), typed);
            } catch (VaultCrypto.WrongPasswordException e) {
                AppLog.fineVault("senha não abriu o arquivo do celular", e);
                error.setText(app.text("error.master.wrong.backup"));
                event.consume();
            } catch (IOException e) {
                AppLog.plain("falha de IO ao ler o arquivo do celular", e);
                error.setText(app.text("error.restore.failed", e.getMessage()));
                event.consume();
            } catch (PasswordStorage.VaultFileException e) {
                AppLog.vault("arquivo do celular não é um cofre legível", e);
                error.setText(app.text("error.restore.corrupt"));
                event.consume();
            } finally {
                java.util.Arrays.fill(typed, '\0');
            }
        });
        Optional<ButtonType> answer = dialog.showAndWait();
        return answer.isPresent() && answer.get() == okType ? result[0] : null;
    }
}
