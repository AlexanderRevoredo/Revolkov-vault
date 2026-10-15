package com.revolkov.vault;

import com.revolkov.vault.service.AppLog;
import com.revolkov.vault.service.AutoBackup;
import com.revolkov.vault.service.BackupFailure;
import com.revolkov.vault.service.BackupRecord;
import com.revolkov.vault.service.PasswordStorage;
import com.revolkov.vault.service.UserPreferences;
import com.revolkov.vault.ui.AppIcons;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

/**
 * Página "Backups": cartão principal (backup do cofre, com o estado real),
 * backup automático, cartão de restaurar e, abaixo e mais discreta, a seção
 * de migração (importar / exportar CSV). As ações em si ficam em
 * BackupActions e ImportDialog — várias também são chamadas de fora daqui.
 *
 * O estado vem do registro gravado DENTRO do cofre (BackupRecord): por
 * isso acompanha o cofre certo depois de restaurar ou redefinir. Sem
 * registro, mas com uma data antiga em settings.properties (backups feitos
 * antes desta versão), o app diz que não consegue confirmar — nunca
 * presume que está em dia.
 */
final class BackupPage {

    /** Estado do backup do cofre ABERTO, a partir do que dá para saber com certeza. */
    private enum BackupState { NONE, CHANGED, UP_TO_DATE, UNKNOWN }

    private final AppContext app;
    private final BackupActions actions;

    BackupPage(AppContext app) {
        this.app = app;
        this.actions = new BackupActions(app);
    }

    Region build() {
        VBox box = app.pageBody();
        box.getStyleClass().add("backup-page");
        box.getChildren().addAll(mainCard(), autoBackupCard(), restoreCard(), migrationSection());
        return box;
    }

    private Region mainCard() {
        PasswordStorage storage = app.storage();
        Optional<BackupRecord> record = storage == null ? Optional.empty() : storage.backupRecord();
        long legacyAt = UserPreferences.loadLastBackupAt();
        BackupState state = record.isPresent()
                ? (storage.changedSince(record.get()) ? BackupState.CHANGED : BackupState.UP_TO_DATE)
                : (legacyAt > 0 ? BackupState.UNKNOWN : BackupState.NONE);

        Label title = new Label(app.text("backup.card.title"));
        title.getStyleClass().add("backup-card-title");
        Circle dot = new Circle(4);
        dot.getStyleClass().addAll("backup-dot", "backup-dot-" + state.name().toLowerCase(Locale.ROOT));
        Label status = new Label(app.text("backup.state." + state.name().toLowerCase(Locale.ROOT)));
        status.setWrapText(true);
        status.getStyleClass().add("backup-status");
        HBox statusRow = new HBox(8, dot, status);
        statusRow.setAlignment(Pos.CENTER_LEFT);
        VBox heading = new VBox(4, title, statusRow);

        Button create = new Button(app.text("backup.create"));
        create.getStyleClass().add("button-primary");
        create.setMinWidth(Region.USE_PREF_SIZE);
        create.setOnAction(e -> actions.createBackup());

        VBox card = new VBox(12, actionRow(AppIcons.FILE, heading, create));
        card.getStyleClass().addAll("detail-card", "backup-card", "backup-card-main");

        GridPane facts = new GridPane();
        facts.setHgap(18);
        facts.setVgap(6);
        facts.getStyleClass().add("backup-facts");
        if (record.isPresent()) {
            addFact(facts, 0, app.text("backup.fact.created"), app.dateTime(record.get().createdAt()));
            addFact(facts, 1, app.text("backup.fact.file"), record.get().fileName());
        } else if (state == BackupState.UNKNOWN) {
            addFact(facts, 0, app.text("backup.fact.legacy"), app.dateTime(legacyAt));
        }
        if (!facts.getChildren().isEmpty()) {
            card.getChildren().add(facts);
        }
        if (state == BackupState.UNKNOWN) {
            card.getChildren().add(note(app.text("backup.state.unknown.note")));
        }
        Region rule = new Region();
        rule.getStyleClass().add("backup-rule");
        card.getChildren().addAll(rule, note(app.text("backup.hint.offsite")));
        if (record.isPresent()) {
            card.getChildren().add(note(app.text("backup.hint.not.monitored")));
        }
        return card;
    }

    /**
     * Cartão "Backup automático": desligado até a pessoa escolher uma pasta.
     * Ligado, mostra a pasta e a regra (ao bloquear/fechar, se mudou; 10
     * cópias). Uma falha registrada (ver MainApp.runAutoBackup) aparece aqui.
     */
    private Region autoBackupCard() {
        Path folder = UserPreferences.loadAutoBackupDir();
        long failedAt = UserPreferences.loadAutoBackupFailedAt();
        boolean failed = folder != null && failedAt > 0;

        Label title = new Label(app.text("autobackup.title"));
        title.getStyleClass().add("backup-card-title-secondary");
        Circle dot = new Circle(4);
        dot.getStyleClass().addAll("backup-dot",
                folder == null ? "backup-dot-none" : failed ? "backup-dot-changed" : "backup-dot-up_to_date");
        Label status = new Label(folder == null ? app.text("autobackup.state.off")
                : failed ? app.text("autobackup.state.failed", app.dateTime(failedAt), autoBackupReasonText())
                : app.text("autobackup.state.on", AutoBackup.KEEP));
        status.setWrapText(true);
        status.getStyleClass().add("backup-status");
        HBox statusRow = new HBox(8, dot, status);
        statusRow.setAlignment(Pos.TOP_LEFT);
        VBox texts = new VBox(4, title, statusRow);
        if (folder != null) {
            Label path = new Label(folder.toString());
            path.setWrapText(true);
            path.getStyleClass().add("detail-value");
            texts.getChildren().add(path);
        }
        Label desc = new Label(app.text("autobackup.desc", AutoBackup.KEEP));
        desc.setWrapText(true);
        desc.getStyleClass().add("backup-desc");
        texts.getChildren().add(desc);

        Button choose = new Button(app.text(folder == null ? "autobackup.choose" : "autobackup.change"));
        choose.getStyleClass().add("button-secondary");
        choose.setMinWidth(Region.USE_PREF_SIZE);
        choose.setOnAction(e -> actions.chooseAutoBackupFolder());
        VBox card = new VBox(actionRow(AppIcons.FILE, texts, choose));
        if (folder != null) {
            Button open = new Button(app.text("backup.created.open.folder"));
            open.getStyleClass().add("button-ghost");
            open.setOnAction(e -> {
                try {
                    java.awt.Desktop.getDesktop().open(folder.toFile());
                } catch (IOException | RuntimeException ex) {
                    AppLog.plain("falha ao abrir a pasta do backup automático", ex);
                    app.status(app.text("backup.created.open.failed"), false);
                }
            });
            Button off = new Button(app.text("autobackup.turn.off"));
            off.getStyleClass().add("button-ghost");
            off.setOnAction(e -> {
                UserPreferences.saveAutoBackupDir(null);
                app.refreshIfShown("backup");
                app.status(app.text("autobackup.turned.off"), true);
            });
            HBox extra = new HBox(4, open, off);
            extra.setPadding(new Insets(2, 0, 0, 26));
            card.getChildren().add(extra);
        }
        card.getStyleClass().addAll("detail-card", "backup-card");
        return card;
    }

    private String autoBackupReasonText() {
        String saved = UserPreferences.loadAutoBackupFailedReason();
        BackupFailure.Reason reason;
        try {
            reason = BackupFailure.Reason.valueOf(saved);
        } catch (IllegalArgumentException e) {
            reason = BackupFailure.Reason.OTHER;
        }
        return app.text("autobackup.reason." + reason.name().toLowerCase(Locale.ROOT));
    }

    private Region restoreCard() {
        Label title = new Label(app.text("restore.card.title"));
        title.getStyleClass().add("backup-card-title-secondary");
        Label desc = new Label(app.text("restore.card.desc"));
        desc.setWrapText(true);
        desc.getStyleClass().add("backup-desc");
        Button restore = new Button(app.text("restore.card.action"));
        restore.getStyleClass().add("button-secondary");
        restore.setMinWidth(Region.USE_PREF_SIZE);
        restore.setOnAction(e -> actions.restore());
        // Conferir um backup antigo SEM restaurar: abre e lê tudo, não grava nada.
        Button verify = new Button(app.text("verify.card.action"));
        verify.getStyleClass().add("button-ghost");
        verify.setOnAction(e -> actions.verify());
        HBox verifyRow = new HBox(verify);
        // 26 = recuo do texto (ícone + espaço) menos o padding interno do botão
        verifyRow.setPadding(new Insets(2, 0, 0, 26));
        VBox card = new VBox(actionRow(AppIcons.RESTORE, new VBox(4, title, desc), restore), verifyRow);
        card.getStyleClass().addAll("detail-card", "backup-card");
        return card;
    }

    private Region migrationSection() {
        Label section = new Label(app.text("backup.section.migration"));
        section.getStyleClass().add("backup-section-label");
        Region line = new Region();
        line.getStyleClass().add("backup-rule");
        HBox.setHgrow(line, Priority.ALWAYS);
        HBox header = new HBox(12, section, line);
        header.setAlignment(Pos.CENTER_LEFT);

        Label title = new Label(app.text("import.card.title"));
        title.getStyleClass().add("backup-card-title-secondary");
        Label desc = new Label(app.text("import.card.desc"));
        desc.setWrapText(true);
        desc.getStyleClass().add("backup-desc");
        Button importBtn = new Button(app.text("import.card.action"));
        importBtn.getStyleClass().add("button-secondary");
        importBtn.setMinWidth(Region.USE_PREF_SIZE);
        importBtn.setOnAction(e -> new ImportDialog(app).run());
        Region row = actionRow(AppIcons.SWAP, new VBox(4, title, desc), importBtn);
        row.getStyleClass().add("backup-migration-row");

        Label exTitle = new Label(app.text("export.card.title"));
        exTitle.getStyleClass().add("backup-card-title-secondary");
        Label exDesc = new Label(app.text("export.card.desc"));
        exDesc.setWrapText(true);
        exDesc.getStyleClass().add("backup-desc");
        Button exportBtn = new Button(app.text("export.card.action"));
        exportBtn.getStyleClass().add("button-secondary");
        exportBtn.setMinWidth(Region.USE_PREF_SIZE);
        exportBtn.setDisable(app.entries().isEmpty());
        exportBtn.setOnAction(e -> actions.exportCsv());
        Region exRow = actionRow(AppIcons.FILE, new VBox(4, exTitle, exDesc), exportBtn);
        exRow.getStyleClass().add("backup-migration-row");
        VBox box = new VBox(10, header, row, exRow);
        box.getStyleClass().add("backup-migration");
        return box;
    }

    private static void addFact(GridPane grid, int row, String label, String value) {
        Label l = new Label(label);
        l.getStyleClass().add("detail-field-label");
        Label v = new Label(value);
        v.getStyleClass().add("detail-value");
        v.setWrapText(true);
        grid.add(l, 0, row);
        grid.add(v, 1, row);
    }

    private static Label note(String text) {
        Label l = new Label(text);
        l.setWrapText(true);
        l.getStyleClass().add("field-help");
        return l;
    }

    /**
     * Linha "ícone + textos à esquerda, ação à direita". Em largura pequena a
     * ação desce para baixo do texto, em vez de espremer ou passar por cima.
     */
    private static Region actionRow(String iconPath, Region texts, Button action) {
        Node icon = AppIcons.icon(iconPath, 26, "app-icon-large");
        StackPane iconBox = new StackPane(icon);
        iconBox.getStyleClass().add("backup-icon");
        iconBox.setMinWidth(Region.USE_PREF_SIZE);
        texts.setMinWidth(0);
        HBox.setHgrow(texts, Priority.ALWAYS);
        HBox left = new HBox(14, iconBox, texts);
        left.setAlignment(Pos.TOP_LEFT);
        HBox.setHgrow(left, Priority.ALWAYS);
        left.setMinWidth(0);

        HBox wide = new HBox(16);
        wide.setAlignment(Pos.CENTER_LEFT);
        VBox narrow = new VBox(12);
        StackPane host = new StackPane();
        Runnable place = () -> {
            boolean small = host.getWidth() > 0 && host.getWidth() < 560;
            if (small && !narrow.getChildren().contains(left)) {
                wide.getChildren().clear();
                HBox actionBox = new HBox(action);
                actionBox.setPadding(new Insets(0, 0, 0, 40));
                narrow.getChildren().setAll(left, actionBox);
                host.getChildren().setAll(narrow);
            } else if (!small && !wide.getChildren().contains(left)) {
                narrow.getChildren().clear();
                wide.getChildren().setAll(left, action);
                host.getChildren().setAll(wide);
            }
        };
        wide.getChildren().setAll(left, action);
        host.getChildren().setAll(wide);
        host.widthProperty().addListener((o, a, b) -> place.run());
        return host;
    }
}
