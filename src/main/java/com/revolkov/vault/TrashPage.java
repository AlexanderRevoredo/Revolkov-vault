package com.revolkov.vault;

import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.service.AccountMask;
import com.revolkov.vault.service.UserPreferences;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.List;

/**
 * Página "Lixeira": credenciais excluídas nos últimos 30 dias, com
 * Restaurar, Excluir de vez e Esvaziar. Os itens moram no próprio cofre
 * (ver PasswordStorage.loadTrash / saveAll(ativas, lixeira)).
 */
final class TrashPage {

    private final AppContext app;

    TrashPage(AppContext app) {
        this.app = app;
    }

    Region build() {
        VBox box = app.pageBody();
        box.getStyleClass().add("trash-page");
        List<PasswordEntry> trash = app.storage() == null ? List.of() : app.storage().loadTrash();
        if (trash.isEmpty()) {
            Label empty = new Label(app.text("trash.empty"));
            empty.setWrapText(true);
            empty.getStyleClass().add("field-help");
            VBox card = new VBox(empty);
            card.getStyleClass().add("detail-card");
            box.getChildren().add(card);
            return box;
        }
        Label count = new Label(app.text(trash.size() == 1 ? "trash.count.one" : "trash.count.other", trash.size()));
        count.getStyleClass().add("backup-card-title-secondary");
        HBox.setHgrow(count, Priority.ALWAYS);
        count.setMaxWidth(Double.MAX_VALUE);
        Button emptyAll = new Button(app.text("trash.empty.all"));
        emptyAll.getStyleClass().add("button-secondary");
        emptyAll.setMinWidth(Region.USE_PREF_SIZE);
        emptyAll.setOnAction(a -> emptyTrash());
        HBox head = new HBox(12, count, emptyAll);
        head.setAlignment(Pos.CENTER_LEFT);

        VBox list = new VBox();
        list.getStyleClass().add("detail-card");
        long now = System.currentTimeMillis();
        for (PasswordEntry t : trash) {
            if (!list.getChildren().isEmpty()) {
                list.getChildren().add(new Separator());
            }
            list.getChildren().add(row(t, now));
        }
        box.getChildren().addAll(head, list);
        return box;
    }

    private Region row(PasswordEntry t, long now) {
        Region mono = app.avatar(t, "monogram");
        Label name = new Label(t.getService());
        name.getStyleClass().add("cell-name");
        name.setMinWidth(0);
        app.tipWhenTruncated(name);
        long msLeft = t.getDeletedAt() + PasswordEntry.TRASH_RETENTION_MS - now;
        long daysLeft = Math.max(1, (msLeft + 86_399_999L) / 86_400_000L);
        Label when = new Label(app.text("trash.row.when", app.dateTime(t.getDeletedAt()),
                app.text(daysLeft == 1 ? "trash.days.one" : "trash.days.other", daysLeft)));
        when.getStyleClass().add("trash-when");
        when.setWrapText(true);
        VBox texts = new VBox(1, name);
        if (!t.getAccount().isBlank()) {
            Label acc = new Label(AccountMask.mask(t.getAccount()));
            acc.getStyleClass().add("cell-account");
            acc.setMinWidth(0);
            app.tipWhenTruncated(acc);
            texts.getChildren().add(acc);
        }
        texts.getChildren().add(when);
        texts.setMinWidth(0);
        HBox.setHgrow(texts, Priority.ALWAYS);
        Button restore = new Button(app.text("trash.restore"));
        restore.getStyleClass().add("button-secondary");
        restore.setMinWidth(Region.USE_PREF_SIZE);
        restore.setOnAction(a -> restore(t));
        Button purge = new Button(app.text("trash.purge"));
        purge.getStyleClass().add("button-ghost");
        purge.setMinWidth(Region.USE_PREF_SIZE);
        purge.setOnAction(a -> purge(t));
        HBox row = new HBox(10, mono, texts, restore, purge);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("trash-row");
        return row;
    }

    private void restore(PasswordEntry t) {
        List<PasswordEntry> trash = new ArrayList<>(app.storage().loadTrash());
        trash.removeIf(x -> x.getId().equals(t.getId()));
        PasswordEntry back = t.restored();
        List<PasswordEntry> updated = new ArrayList<>(app.entries());
        updated.add(back);
        if (!app.persist(updated, trash)) {
            return;
        }
        app.entries().add(back);
        UserPreferences.markBackupPendingIfNeeded();
        app.navigate("trash");
        app.status(app.text("trash.restored", t.getService()), true);
    }

    private void purge(PasswordEntry t) {
        if (!confirmPermanent(app.text("trash.purge.header", t.getService()))) {
            return;
        }
        List<PasswordEntry> trash = new ArrayList<>(app.storage().loadTrash());
        trash.removeIf(x -> x.getId().equals(t.getId()));
        if (!app.persist(new ArrayList<>(app.entries()), trash)) {
            return;
        }
        app.navigate("trash");
        app.status(app.text("trash.purged"), true);
    }

    private void emptyTrash() {
        int n = app.storage().loadTrash().size();
        if (n == 0 || !confirmPermanent(app.text(n == 1 ? "trash.empty.header.one" : "trash.empty.header.other", n))) {
            return;
        }
        if (!app.persist(new ArrayList<>(app.entries()), List.of())) {
            return;
        }
        app.navigate("trash");
        app.status(app.text("trash.emptied"), true);
    }

    /** Exclusão definitiva: o texto diz o que some e o que continua nos backups. Enter cancela. */
    private boolean confirmPermanent(String header) {
        Alert alert = new Alert(Alert.AlertType.WARNING);
        alert.setTitle(app.text("trash.purge.title"));
        alert.setHeaderText(header);
        Dialogs.setWrappingContent(alert, app.text("trash.purge.content"));
        app.styleDialog(alert);
        ButtonType deleteType = new ButtonType(app.text("trash.purge.confirm"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(cancelType, deleteType);
        Dialogs.enterCancels(alert.getDialogPane(), deleteType, cancelType);
        return alert.showAndWait().orElse(cancelType) == deleteType;
    }
}
