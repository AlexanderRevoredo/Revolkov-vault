package com.revolkov.vault;

import com.revolkov.vault.service.AppVersion;
import javafx.geometry.Insets;
import javafx.geometry.VPos;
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
        box.getChildren().addAll(
                app.fieldBlock(appName, new VBox(4, about, version)),
                app.fieldBlock(app.text("menu.shortcuts"), shortcutsGrid()));
        return box;
    }

    /** Popup de atalhos disparado por F1 (a mesma grade também vive na Ajuda). */
    void showShortcutsDialog() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(app.text("shortcuts.title"));
        dialog.setHeaderText(app.text("shortcuts.header"));
        dialog.getDialogPane().setContent(shortcutsGrid());
        dialog.getDialogPane().getButtonTypes().add(
                new ButtonType(app.text("button.close"), ButtonBar.ButtonData.CANCEL_CLOSE));
        app.styleDialog(dialog);
        dialog.showAndWait();
    }

    /** Grade "tecla — ação". */
    private Region shortcutsGrid() {
        GridPane grid = new GridPane();
        grid.setHgap(14);
        grid.setVgap(7);
        ColumnConstraints keyCol = new ColumnConstraints();
        keyCol.setMinWidth(88);
        grid.getColumnConstraints().add(keyCol);
        int r = 0;
        r = group(grid, r, app.text("shortcuts.group.general"));
        r = shortcut(grid, r, "Ctrl + F", app.text("shortcuts.general.search"));
        r = shortcut(grid, r, "Ctrl + N", app.text("shortcuts.general.new"));
        r = shortcut(grid, r, "Ctrl + L", app.text("nav.lock"));
        r = shortcut(grid, r, "F1", app.text("shortcuts.general.help"));
        r = group(grid, r, app.text("shortcuts.group.form"));
        r = shortcut(grid, r, "Enter", app.text("shortcuts.form.enter"));
        r = group(grid, r, app.text("shortcuts.group.list"));
        r = shortcut(grid, r, "Delete", app.text("shortcuts.list.delete"));
        r = group(grid, r, app.text("shortcuts.group.dialogs"));
        shortcut(grid, r, "Enter", app.text("shortcuts.dialogs.enter"));
        return grid;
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
