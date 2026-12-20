package com.revolkov.vault;

import com.revolkov.vault.service.AppVersion;
import javafx.geometry.Insets;
import javafx.geometry.VPos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/** Página "Ajuda" (sobre + versão + atalhos) e o popup de atalhos do F1. */
final class HelpPage {

    private final AppContext app;
    private final String appName;

    HelpPage(AppContext app, String appName) {
        this.app = app;
        this.appName = appName;
    }

    Region build() {
        VBox box = app.pageBody();
        Label about = new Label(app.text("about.content"));
        about.setWrapText(true);
        Label version = new Label(app.text("about.version", AppVersion.get()));
        version.getStyleClass().add("field-help");
        Label editHint = new Label(app.text("shortcuts.edit.hint"));
        editHint.setWrapText(true);
        editHint.getStyleClass().add("field-help");
        Button reset = new Button(app.text("shortcuts.reset"));
        reset.getStyleClass().add("button-ghost");
        VBox shortcuts = new VBox(10, editHint, shortcutsGrid(true), reset);
        reset.setOnAction(e -> {
            Shortcuts.resetAll();
            app.shortcutsChanged();
            app.navigate("help"); // redesenha a página com os padrões
        });
        box.getChildren().addAll(
                app.fieldBlock(appName, new VBox(4, about, version)),
                app.fieldBlock(app.text("menu.shortcuts"), shortcuts));
        return box;
    }

    /** Popup de atalhos disparado por F1 (a mesma grade, só para ler, também vive na Ajuda). */
    void showShortcutsDialog() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(app.text("shortcuts.title"));
        dialog.setHeaderText(app.text("shortcuts.header"));
        dialog.getDialogPane().setContent(shortcutsGrid(false));
        dialog.getDialogPane().getButtonTypes().add(
                new ButtonType(app.text("button.close"), ButtonBar.ButtonData.CANCEL_CLOSE));
        app.styleDialog(dialog);
        dialog.showAndWait();
    }

    /** Grade "tecla — ação"; editable: as teclas das ações configuráveis viram botões. */
    private Region shortcutsGrid(boolean editable) {
        GridPane grid = new GridPane();
        grid.setHgap(14);
        grid.setVgap(7);
        ColumnConstraints keyCol = new ColumnConstraints();
        keyCol.setMinWidth(120);
        grid.getColumnConstraints().add(keyCol);
        int r = 0;
        r = group(grid, r, app.text("shortcuts.group.general"));
        for (Shortcuts.Action a : Shortcuts.Action.values()) {
            if (!a.global) {
                r = editable ? editableShortcut(grid, r, a) : shortcut(grid, r, Shortcuts.display(Shortcuts.get(a)), app.text(a.labelKey));
            }
        }
        r = group(grid, r, app.text("shortcuts.group.outside"));
        r = editable ? editableShortcut(grid, r, Shortcuts.Action.AUTOTYPE)
                : shortcut(grid, r, Shortcuts.display(Shortcuts.get(Shortcuts.Action.AUTOTYPE)), app.text(Shortcuts.Action.AUTOTYPE.labelKey));
        r = group(grid, r, app.text("shortcuts.group.form"));
        r = shortcut(grid, r, "Enter", app.text("shortcuts.form.enter"));
        r = group(grid, r, app.text("shortcuts.group.list"));
        r = shortcut(grid, r, "Delete", app.text("shortcuts.list.delete"));
        r = shortcut(grid, r, app.text("shortcuts.list.rightclick.key"), app.text("shortcuts.list.rightclick"));
        r = group(grid, r, app.text("shortcuts.group.dialogs"));
        shortcut(grid, r, "Enter", app.text("shortcuts.dialogs.enter"));
        return grid;
    }

    /**
     * Tecla clicável: clicar e apertar a combinação nova. Esc cancela. Enquanto
     * grava, os atalhos da janela ficam desligados (apertar Ctrl+L para
     * escolher não pode bloquear o cofre).
     */
    private int editableShortcut(GridPane grid, int row, Shortcuts.Action action) {
        Button key = new Button(Shortcuts.display(Shortcuts.get(action)));
        key.getStyleClass().addAll("kbd", "shortcut-key");
        key.setTooltip(new javafx.scene.control.Tooltip(app.text("shortcuts.edit.tooltip")));
        key.setMinWidth(Region.USE_PREF_SIZE);
        Label desc = new Label(app.text(action.labelKey));
        desc.setWrapText(true);
        desc.setMaxWidth(340);
        Label message = new Label();
        message.setWrapText(true);
        message.setMaxWidth(340);
        message.getStyleClass().add("error-label");
        message.setManaged(false);
        VBox texts = new VBox(2, desc, message);

        boolean[] recording = {false};
        java.util.Map<javafx.scene.input.KeyCombination, Runnable> saved = new java.util.HashMap<>();
        Runnable stop = () -> {
            recording[0] = false;
            key.getStyleClass().remove("shortcut-key-recording");
            key.setText(Shortcuts.display(Shortcuts.get(action)));
            if (key.getScene() != null && !saved.isEmpty()) {
                key.getScene().getAccelerators().putAll(saved);
                saved.clear();
            }
        };
        key.setOnAction(e -> {
            if (recording[0]) {
                return;
            }
            recording[0] = true;
            message.setText("");
            message.setManaged(false);
            key.getStyleClass().add("shortcut-key-recording");
            key.setText(app.text("shortcuts.press"));
            saved.putAll(key.getScene().getAccelerators());
            key.getScene().getAccelerators().clear();
        });
        key.focusedProperty().addListener((o, was, now) -> {
            if (!now && recording[0]) {
                stop.run();
            }
        });
        key.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            if (!recording[0]) {
                return;
            }
            e.consume();
            if (e.getCode() == javafx.scene.input.KeyCode.ESCAPE) {
                stop.run();
                return;
            }
            Shortcuts.fromEvent(e).ifPresent(combo -> {
                java.util.Optional<Shortcuts.Action> other = Shortcuts.conflict(action, combo);
                if (other.isPresent()) {
                    message.setText(app.text("shortcuts.conflict", Shortcuts.display(combo), app.text(other.get().labelKey)));
                    message.setManaged(true);
                    return;
                }
                if (action.global && Shortcuts.gnomeAccelerator(combo).isEmpty()) {
                    message.setText(app.text("shortcuts.global.unsupported"));
                    message.setManaged(true);
                    return;
                }
                Shortcuts.set(action, combo);
                stop.run(); // devolve os atalhos antigos...
                app.shortcutsChanged(); // ...e já troca pelos novos
            });
        });
        GridPane.setValignment(key, VPos.TOP);
        grid.add(key, 0, row);
        grid.add(texts, 1, row);
        return row + 1;
    }

    private static int group(GridPane grid, int row, String title) {
        Label label = new Label(title);
        label.getStyleClass().add("shortcuts-group");
        GridPane.setColumnSpan(label, 2);
        if (row > 0) {
            GridPane.setMargin(label, new Insets(12, 0, 2, 0));
        }
        grid.add(label, 0, row);
        return row + 1;
    }

    private static int shortcut(GridPane grid, int row, String keys, String description) {
        Label key = new Label(keys);
        key.getStyleClass().add("kbd");
        GridPane.setValignment(key, VPos.TOP);
        Label desc = new Label(description);
        desc.setWrapText(true);
        desc.setMaxWidth(340);
        grid.add(key, 0, row);
        grid.add(desc, 1, row);
        return row + 1;
    }
}
