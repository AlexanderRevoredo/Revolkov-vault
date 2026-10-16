package com.revolkov.vault;

import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.service.AppLog;
import com.revolkov.vault.service.BackupPolicy;
import com.revolkov.vault.service.CsvParser;
import com.revolkov.vault.service.SecureDelete;
import com.revolkov.vault.service.UserPreferences;
import com.revolkov.vault.service.VaultImporter;
import com.revolkov.vault.service.VaultImporter.Field;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.cell.PropertyValueFactory;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.util.StringConverter;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * "Importar de outro gerenciador" (CSV) — ver CsvParser e VaultImporter.
 *
 * Escolhe um CSV exportado, detecta o formato pelo cabeçalho, deixa o
 * usuário conferir/ajustar o mapeamento de colunas numa prévia, e adiciona
 * as credenciais ao cofre. No fim, oferece apagar o arquivo exportado (que
 * está em texto puro).
 */
final class ImportDialog {

    private final AppContext app;

    ImportDialog(AppContext app) {
        this.app = app;
    }

    void run() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(app.text("import.chooser.title"));
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(app.text("import.chooser.filter"), "*.csv"));
        File file = chooser.showOpenDialog(app.window());
        if (file == null) {
            return;
        }

        List<List<String>> rows;
        try {
            rows = CsvParser.parse(decodeCsv(Files.readAllBytes(file.toPath())));
        } catch (IOException | RuntimeException e) {
            AppLog.plain("falha ao ler o CSV para importar", e);
            app.dialogs().error(app.text("import.error.read", String.valueOf(e.getMessage())));
            return;
        }
        if (rows.size() < 2) {
            app.dialogs().error(app.text("import.error.empty"));
            return;
        }
        List<String> headers = rows.get(0);
        List<List<String>> dataRows = new ArrayList<>(rows.subList(1, rows.size()));

        // --- seletor de formato de origem ---
        ComboBox<VaultImporter.Preset> presetCombo = new ComboBox<>();
        presetCombo.getItems().add(null); // "Genérico / outro"
        presetCombo.getItems().addAll(VaultImporter.presets());
        presetCombo.setConverter(new StringConverter<>() {
            @Override public String toString(VaultImporter.Preset p) {
                return p == null ? app.text("import.source.generic") : p.displayName();
            }
            @Override public VaultImporter.Preset fromString(String s) { return null; }
        });

        // --- combos de mapeamento coluna -> campo ---
        List<String> columnOptions = new ArrayList<>();
        columnOptions.add(null); // "(nenhuma)"
        columnOptions.addAll(headers);
        StringConverter<String> headerConv = new StringConverter<>() {
            @Override public String toString(String s) { return s == null ? app.text("import.map.none") : s; }
            @Override public String fromString(String s) { return s; }
        };
        List<Field> mappable = List.of(Field.SERVICE, Field.ACCOUNT, Field.PASSWORD, Field.URL, Field.NOTES);
        Map<Field, ComboBox<String>> combos = new EnumMap<>(Field.class);
        for (Field f : mappable) {
            ComboBox<String> c = new ComboBox<>();
            c.getItems().addAll(columnOptions);
            c.setConverter(headerConv);
            c.setMaxWidth(Double.MAX_VALUE);
            combos.put(f, c);
        }

        // --- prévia ---
        TableView<PasswordEntry> preview = new TableView<>();
        preview.setPrefHeight(170);
        preview.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        preview.getColumns().addAll(List.of(
                previewCol(app.text("service"), "service"),
                previewCol(app.text("account"), "account"),
                previewCol(app.text("url"), "url")));
        TableColumn<PasswordEntry, String> pwCol = new TableColumn<>(app.text("password"));
        pwCol.setCellValueFactory(d -> new ReadOnlyStringWrapper(MainApp.MASKED_PASSWORD));
        preview.getColumns().add(pwCol);
        Label countLabel = new Label();
        countLabel.getStyleClass().add("status-neutral");

        // --- o que fazer com duplicados (serviço + conta iguais) ---
        ToggleGroup dedupe = new ToggleGroup();
        RadioButton rbSkip = dedupeRadio(dedupe, app.text("import.dedupe.skip"), "skip", true);
        RadioButton rbReplace = dedupeRadio(dedupe, app.text("import.dedupe.replace"), "replace", false);
        RadioButton rbKeep = dedupeRadio(dedupe, app.text("import.dedupe.keep"), "keep", false);

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(app.text("import.title"));
        dialog.setHeaderText(app.text("import.header"));
        app.styleDialog(dialog);
        ButtonType importType = new ButtonType(app.text("import.button"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(importType, cancelType);
        Node importButton = dialog.getDialogPane().lookupButton(importType);

        Runnable refresh = () -> {
            Map<Field, Integer> m = currentMapping(combos, presetCombo.getValue(), headers);
            List<String> accFallback = presetCombo.getValue() == null
                    ? null : presetCombo.getValue().aliases().get(Field.ACCOUNT);
            int previewN = Math.min(8, dataRows.size());
            preview.getItems().setAll(
                    VaultImporter.build(dataRows.subList(0, previewN), m, accFallback, headers).entries());
            VaultImporter.Result full = VaultImporter.build(dataRows, m, accFallback, headers);
            countLabel.setText(app.text("import.preview", full.entries().size(), full.totalRows()));
            importButton.setDisable(m.get(Field.PASSWORD) < 0);
        };

        presetCombo.valueProperty().addListener((o, oldV, p) -> {
            Map<Field, Integer> am = VaultImporter.autoMap(headers, p);
            combos.forEach((f, c) -> c.setValue(am.get(f) >= 0 ? headers.get(am.get(f)) : null));
            refresh.run();
        });
        combos.values().forEach(c -> c.valueProperty().addListener((o, a, b) -> refresh.run()));

        presetCombo.setValue(VaultImporter.detect(headers)); // dispara o listener -> preenche combos + refresh

        GridPane mapGrid = new GridPane();
        mapGrid.setHgap(10);
        mapGrid.setVgap(6);
        ColumnConstraints lc = new ColumnConstraints();
        lc.setMinWidth(70);
        ColumnConstraints fc = new ColumnConstraints();
        fc.setHgrow(Priority.ALWAYS);
        mapGrid.getColumnConstraints().addAll(lc, fc);
        int gr = 0;
        for (Field f : mappable) {
            Label mapLabel = new Label(app.text(fieldLabelKey(f)) + ":");
            mapLabel.setLabelFor(combos.get(f)); // o leitor de tela anuncia "Senha:", "Conta:"...
            mapGrid.addRow(gr++, mapLabel, combos.get(f));
        }

        Label sourceLabel = new Label(app.text("import.source"));
        sourceLabel.setLabelFor(presetCombo);
        VBox content = new VBox(12,
                new HBox(8, sourceLabel, presetCombo),
                mapGrid,
                countLabel,
                preview,
                new Label(app.text("import.dedupe")),
                new VBox(4, rbSkip, rbReplace, rbKeep));
        content.setPrefWidth(520);
        dialog.getDialogPane().setContent(content);

        if (dialog.showAndWait().orElse(cancelType) != importType) {
            return;
        }

        Map<Field, Integer> mapping = currentMapping(combos, presetCombo.getValue(), headers);
        List<String> accFallback = presetCombo.getValue() == null
                ? null : presetCombo.getValue().aliases().get(Field.ACCOUNT);
        VaultImporter.Result built = VaultImporter.build(dataRows, mapping, accFallback, headers,
                UserPreferences.loadTotpEnabled());

        String mode = (String) dedupe.getSelectedToggle().getUserData();
        // Trabalha numa cópia: a lista da tela só muda se o cofre for gravado.
        List<PasswordEntry> updated = new ArrayList<>(app.entries());
        Set<String> keys = new HashSet<>();
        for (PasswordEntry e : updated) {
            keys.add(dedupeKey(e));
        }
        int added = 0;
        int skippedDup = 0;
        long importedAt = System.currentTimeMillis();
        for (PasswordEntry imported : built.entries()) {
            PasswordEntry e = imported.asNew(importedAt); // identificador e datas próprios
            String k = dedupeKey(e);
            boolean dup = keys.contains(k);
            if (dup && "skip".equals(mode)) {
                skippedDup++;
                continue;
            }
            if (dup && "replace".equals(mode)) {
                updated.removeIf(x -> dedupeKey(x).equals(k));
            }
            updated.add(e);
            keys.add(k);
            added++;
        }
        if (added > 0) {
            if (!app.persistActive(updated)) {
                return; // nada importado: lista e cofre continuam como antes
            }
            app.updateEntries(updated);
        }
        if (BackupPolicy.importNeedsBackup(added)) {
            UserPreferences.markBackupPendingIfNeeded(); // ver MainApp.checkBackupReminder
        }
        AppLog.plain("importadas " + added + " credenciais de arquivo CSV");
        app.refreshIfShown("backup"); // a importação muda o estado "há alterações"
        app.status(app.text("import.result", added, skippedDup, built.skippedNoPassword()), true);
        offerToShred(file.toPath());
    }

    /** Recolhe o mapeamento atual dos combos + TOTP/pasta do preset selecionado. */
    private static Map<Field, Integer> currentMapping(Map<Field, ComboBox<String>> combos,
                                                      VaultImporter.Preset preset, List<String> headers) {
        Map<Field, Integer> m = new EnumMap<>(Field.class);
        for (Field f : Field.values()) {
            m.put(f, -1);
        }
        combos.forEach((f, c) -> m.put(f, c.getValue() == null ? -1 : headers.indexOf(c.getValue())));
        if (preset != null) {
            Map<Field, Integer> pm = VaultImporter.autoMap(headers, preset);
            m.put(Field.TOTP, pm.get(Field.TOTP));   // não é mapeável pelo usuário
            m.put(Field.FOLDER, pm.get(Field.FOLDER));
            m.put(Field.FIELDS, pm.get(Field.FIELDS));
            m.put(Field.TYPE, pm.get(Field.TYPE));
        }
        return m;
    }

    private static TableColumn<PasswordEntry, String> previewCol(String title, String property) {
        TableColumn<PasswordEntry, String> col = new TableColumn<>(title);
        col.setCellValueFactory(new PropertyValueFactory<>(property));
        return col;
    }

    private static RadioButton dedupeRadio(ToggleGroup group, String label, String data, boolean selected) {
        RadioButton r = new RadioButton(label);
        r.setToggleGroup(group);
        r.setUserData(data);
        r.setSelected(selected);
        return r;
    }

    private static String fieldLabelKey(Field f) {
        return switch (f) {
            case ACCOUNT -> "account";
            case PASSWORD -> "password";
            case URL -> "url";
            case NOTES -> "notes";
            default -> "service";
        };
    }

    private static String dedupeKey(PasswordEntry e) {
        return (e.getService() + "\u0000" + e.getAccount()).toLowerCase(Locale.ROOT).strip();
    }

    /** Detecta BOM (UTF-8 / UTF-16 LE / BE) e decodifica; senão, assume UTF-8. */
    static String decodeCsv(byte[] bytes) {
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * Depois de importar, oferece apagar o arquivo exportado — ele está em
     * texto puro, com todas as senhas. "Apagar" aqui sobrescreve o conteúdo
     * com bytes aleatórios antes de remover: dificulta a recuperação, mas não
     * é garantia absoluta em SSD (o texto do diálogo diz isso).
     */
    private void offerToShred(Path file) {
        Alert alert = new Alert(Alert.AlertType.WARNING);
        alert.setTitle(app.text("import.shred.title"));
        alert.setHeaderText(app.text("import.shred.header", file.getFileName().toString()));
        Dialogs.setWrappingContent(alert, app.text("import.shred.content"));
        app.styleDialog(alert);
        ButtonType deleteType = new ButtonType(app.text("import.shred.button"), ButtonBar.ButtonData.OK_DONE);
        ButtonType keepType = new ButtonType(app.text("import.shred.keep"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(keepType, deleteType);
        if (alert.showAndWait().orElse(keepType) != deleteType) {
            return;
        }
        try {
            SecureDelete.overwriteAndDelete(file);
            app.status(app.text("import.shred.done"), true);
        } catch (IOException e) {
            AppLog.plain("falha ao apagar o arquivo importado com sobrescrita", e);
            app.status(app.text("import.shred.failed"), false);
        }
    }
}
