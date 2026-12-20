package com.revolkov.vault;

import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.service.ClipboardGuard;
import com.revolkov.vault.service.HelloUnlock;
import com.revolkov.vault.service.UserPreferences;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

import java.util.ArrayList;
import java.util.List;

/**
 * Página "Configurações": tema, idioma, bloqueio automático, prazo da área de
 * transferência, conta na lista e códigos 2FA. Cada controle grava na hora
 * (UserPreferences) — não há botão "Salvar".
 */
final class SettingsPage {

    private final AppContext app;

    SettingsPage(AppContext app) {
        this.app = app;
    }

    /** Preencher em outros programas: liga o atalho global (ver AutoType). */
    private Region autoType() {
        String keys = Shortcuts.display(Shortcuts.get(Shortcuts.Action.AUTOTYPE));
        CheckBox enabled = new CheckBox(app.text("settings.autotype.enabled", keys));
        enabled.setSelected(app.autoTypeEnabled());
        Label help = new Label(app.text("settings.autotype.help"));
        help.setWrapText(true);
        help.getStyleClass().add("field-help");
        Label error = new Label();
        error.setWrapText(true);
        error.getStyleClass().add("error-label");
        error.setManaged(false);
        enabled.selectedProperty().addListener((o, was, on) -> {
            if (on == app.autoTypeEnabled()) {
                return;
            }
            if (!app.setAutoTypeEnabled(on)) {
                error.setText(app.text("settings.autotype.failed"));
                error.setManaged(true);
                enabled.setSelected(was);
            } else {
                error.setText("");
                error.setManaged(false);
            }
        });
        VBox box = new VBox(6, enabled, help, error);
        if (!AutoType.gnomeAvailable()) {
            Label manual = new Label(app.text("autotype.manual", AutoType.triggerCommand()));
            manual.setWrapText(true);
            manual.getStyleClass().add("field-help");
            box.getChildren().add(manual);
        }
        return box;
    }

    Region build() {
        VBox box = app.pageBody();
        box.setStyle("-fx-max-width: 460px;");
        box.getChildren().addAll(
                app.fieldBlock(app.text("settings.theme"), theme()),
                app.fieldBlock(app.text("settings.language"), language()),
                app.fieldBlock(app.text("settings.autolock"), autoLock()),
                app.fieldBlock(app.text("settings.clipboard"), clipboard()),
                app.fieldBlock(app.text("settings.list"), listAccount()),
                app.fieldBlock(app.text("totp.title"), totp()));
        box.getChildren().add(app.fieldBlock(app.text("settings.browser"), browserBridge()));
        box.getChildren().add(app.fieldBlock(app.text("settings.autotype"), autoType()));
        // Só onde o Windows Hello está configurado e o auxiliar existe.
        if (app.hello().available()) {
            box.getChildren().add(app.fieldBlock(app.text("settings.hello"), windowsHello()));
        }
        return box;
    }

    /** Dois rádios em vez de um botão "alternar": o estado atual fica visível, não só a ação. */
    private Region theme() {
        ToggleGroup group = new ToggleGroup();
        RadioButton light = new RadioButton(app.text("settings.theme.light"));
        RadioButton dark = new RadioButton(app.text("settings.theme.dark"));
        light.setToggleGroup(group);
        dark.setToggleGroup(group);
        light.setUserData(Boolean.FALSE);
        dark.setUserData(Boolean.TRUE);
        (app.darkMode() ? dark : light).setSelected(true);
        group.selectedToggleProperty().addListener((o, a, sel) -> {
            if (sel != null) {
                app.setDarkMode(Boolean.TRUE.equals(sel.getUserData()));
            }
        });
        return new VBox(6, light, dark);
    }

    private Region language() {
        ComboBox<String> lang = new ComboBox<>();
        lang.getItems().addAll("Português", "English", "Español");
        String current = app.language().getLanguage();
        lang.setValue(current.equals("en") ? "English" : current.equals("es") ? "Español" : "Português");
        lang.setOnAction(e -> app.changeLanguage(lang.getValue().equals("English") ? "en"
                : lang.getValue().equals("Español") ? "es" : "pt"));
        return lang;
    }

    /** Bloqueio por inatividade: desligado ou 1 a 60 minutos. */
    private Region autoLock() {
        ComboBox<Integer> autolock = new ComboBox<>();
        for (int o : new int[]{0, 1, 5, 15, 30, 60}) {
            autolock.getItems().add(o);
        }
        autolock.setConverter(new StringConverter<>() {
            @Override public String toString(Integer m) {
                return m == null || m == 0 ? app.text("autolock.off") : app.text("autolock.minutes", m);
            }
            @Override public Integer fromString(String s) { return 0; }
        });
        int cur = UserPreferences.loadAutoLockMinutes();
        autolock.setValue(autolock.getItems().contains(cur) ? cur : 5);
        autolock.valueProperty().addListener((o, a, v) -> {
            if (v != null) {
                UserPreferences.saveAutoLockMinutes(v);
                app.autoLockChanged();
            }
        });
        return new VBox(6, autolock, help("settings.autolock.help"));
    }

    /** Prazo para a senha copiada sair da área de transferência (vale a partir da próxima cópia). */
    private Region clipboard() {
        ComboBox<Integer> delay = new ComboBox<>();
        delay.getItems().addAll(ClipboardGuard.DELAY_OPTIONS_SECONDS);
        delay.setConverter(new StringConverter<>() {
            @Override public String toString(Integer s) {
                return s == null ? "" : app.clipboardDelayText(s);
            }
            @Override public Integer fromString(String s) { return ClipboardGuard.DEFAULT_DELAY_SECONDS; }
        });
        delay.setValue(UserPreferences.loadClipboardClearSeconds());
        delay.valueProperty().addListener((o, a, v) -> {
            if (v != null) {
                UserPreferences.saveClipboardClearSeconds(v);
            }
        });
        return new VBox(6, delay, help("settings.clipboard.help"));
    }

    /** Mostrar ou não a conta (e-mail) embaixo de cada nome na lista. */
    private Region listAccount() {
        CheckBox showAccount = new CheckBox(app.text("settings.list.showaccount"));
        showAccount.setSelected(app.showAccountInList());
        showAccount.selectedProperty().addListener((o, a, on) -> app.setShowAccountInList(on));
        return new VBox(6, showAccount, help("settings.list.showaccount.help"));
    }

    /** "Códigos 2FA": ligar/desligar + apagar todos. */
    private Region totp() {
        CheckBox enabled = new CheckBox(app.text("settings.totp.enabled"));
        enabled.setWrapText(true);
        enabled.setSelected(UserPreferences.loadTotpEnabled());
        long stored = app.entries().stream().filter(PasswordEntry::hasTotp).count();
        Label storedNote = new Label(app.text(stored == 1 ? "settings.totp.stored.one" : "settings.totp.stored.other", stored));
        storedNote.setWrapText(true);
        storedNote.getStyleClass().add("field-help");
        Button clearAll = new Button(app.text("settings.totp.clear"));
        clearAll.getStyleClass().add("button-secondary");
        clearAll.setDisable(stored == 0);
        clearAll.setOnAction(a -> clearAllTotp());
        enabled.selectedProperty().addListener((o, a, on) -> {
            UserPreferences.saveTotpEnabled(on);
            app.status(app.text(on ? "settings.totp.on" : "settings.totp.off"), true);
        });
        return new VBox(6, enabled, help("settings.totp.help"), storedNote, clearAll);
    }

    /** Tira o link 2FA de todas as credenciais, depois de confirmar (Enter cancela). */
    private void clearAllTotp() {
        long n = app.entries().stream().filter(PasswordEntry::hasTotp).count();
        if (n == 0) {
            return;
        }
        Alert alert = new Alert(Alert.AlertType.WARNING);
        alert.setTitle(app.text("totp.clear.title"));
        alert.setHeaderText(app.text(n == 1 ? "totp.clear.header.one" : "totp.clear.header.other", n));
        Dialogs.setWrappingContent(alert, app.text("totp.clear.content"));
        app.styleDialog(alert);
        ButtonType del = new ButtonType(app.text("totp.clear.confirm"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(cancel, del);
        Dialogs.enterCancels(alert.getDialogPane(), del, cancel);
        if (alert.showAndWait().orElse(cancel) != del) {
            return;
        }
        List<PasswordEntry> updated = new ArrayList<>();
        for (PasswordEntry e : app.entries()) {
            updated.add(e.hasTotp() ? e.withTotp("") : e);
        }
        if (!app.persistActive(updated)) {
            return;
        }
        app.replaceEntries(updated);
        UserPreferences.markBackupPendingIfNeeded();
        app.navigate("settings");
        app.status(app.text("totp.cleared"), true);
    }

    /**
     * "Desbloquear com Windows Hello": ligar pede a senha mestre e depois o
     * Hello (PIN, rosto ou digital); desligar não pede nada (só tira um acesso).
     */
    private Region windowsHello() {
        CheckBox on = new CheckBox(app.text("settings.hello.enable"));
        on.setWrapText(true);
        on.setSelected(HelloUnlock.isEnabled());
        boolean[] reverting = {false};
        Runnable revert = () -> {
            reverting[0] = true;
            on.setSelected(!on.isSelected());
            reverting[0] = false;
        };
        on.selectedProperty().addListener((o, was, enable) -> {
            if (reverting[0]) {
                return;
            }
            if (!enable) {
                HelloUnlock.disable(app.hello());
                app.status(app.text("settings.hello.off"), true);
                return;
            }
            if (app.storage() == null || !app.confirmMasterPassword(app.text("confirm.header.hello.enable"))) {
                revert.run();
                return;
            }
            on.setDisable(true);
            com.revolkov.vault.service.PasswordStorage storage = app.storage();
            javafx.concurrent.Task<Void> task = new javafx.concurrent.Task<>() {
                @Override
                protected Void call() throws Exception {
                    HelloUnlock.enable(storage, app.hello(), System.currentTimeMillis());
                    return null;
                }
            };
            task.setOnSucceeded(e -> {
                on.setDisable(false);
                app.status(app.text("settings.hello.on"), true);
            });
            task.setOnFailed(e -> {
                on.setDisable(false);
                revert.run();
                Throwable failure = task.getException();
                boolean canceled = failure instanceof HelloUnlock.HelloException he
                        && he.reason() == HelloUnlock.HelloException.Reason.CANCELED;
                if (!canceled) {
                    com.revolkov.vault.service.AppLog.plain("Windows Hello não foi ligado", failure);
                }
                app.status(app.text(canceled ? "settings.hello.canceled" : "settings.hello.failed"), false);
            });
            Thread worker = new Thread(task, "hello-enable");
            worker.setDaemon(true);
            worker.start();
        });
        return new VBox(6, on, help("settings.hello.help"));
    }

    /**
     * "Integração com o navegador": desligada por padrão. Ligar pede a senha
     * mestre, como tudo que abre um caminho novo até o cofre; desligar não
     * pede nada (só fecha o caminho).
     */
    private Region browserBridge() {
        CheckBox on = new CheckBox(app.text("settings.browser.enable"));
        on.setWrapText(true);
        on.setSelected(app.browserBridgeRunning());
        boolean[] reverting = {false};
        on.selectedProperty().addListener((o, was, enable) -> {
            if (reverting[0]) {
                return;
            }
            boolean ok = !enable
                    || (app.storage() != null && app.confirmMasterPassword(app.text("confirm.header.browser.enable")));
            if (ok) {
                ok = app.setBrowserBridgeEnabled(enable);
            }
            if (!ok) {
                reverting[0] = true;
                on.setSelected(was);
                reverting[0] = false;
                if (enable && app.storage() != null) {
                    app.status(app.text("settings.browser.failed"), false);
                }
                return;
            }
            app.status(app.text(enable ? "settings.browser.on" : "settings.browser.off"), true);
        });
        VBox box = new VBox(6, on, help("settings.browser.help"));
        String host = app.browserHostState();
        if (app.browserBridgeRunning() && !"off".equals(host)) {
            // Estes dois textos citam coisas do Windows; no Linux há uma versão própria.
            boolean linuxText = System.getProperty("os.name", "").startsWith("Linux")
                    && ("dev".equals(host) || "registered".equals(host));
            Label hostNote = help("settings.browser.host." + host + (linuxText ? ".linux" : ""));
            if ("failed".equals(host)) {
                hostNote.getStyleClass().add("changepw-warning");
            }
            box.getChildren().add(hostNote);
        }
        box.getChildren().add(pairedList());
        return box;
    }

    /** Extensões pareadas com este cofre, cada uma com "Remover". */
    private Region pairedList() {
        Label title = new Label(app.text("settings.browser.paired.title"));
        title.getStyleClass().add("field-label");
        VBox list = new VBox(6, title);
        List<com.revolkov.vault.service.BrowserPairing> pairings = app.browserPairings().current();
        if (pairings.isEmpty()) {
            list.getChildren().add(help("settings.browser.paired.none"));
        }
        for (com.revolkov.vault.service.BrowserPairing p : pairings) {
            Label name = new Label(app.text("settings.browser.paired.item",
                    app.browserPairings().browserName(p), p.label(), app.dateTime(p.createdAt())));
            name.setWrapText(true);
            javafx.scene.layout.HBox.setHgrow(name, javafx.scene.layout.Priority.ALWAYS);
            name.setMaxWidth(Double.MAX_VALUE);
            Button remove = new Button(app.text("settings.browser.paired.remove"));
            remove.getStyleClass().add("button-secondary");
            remove.setOnAction(e -> {
                if (app.browserPairings().remove(p.id())) {
                    app.status(app.text("settings.browser.paired.removed", p.label()), true);
                    app.refreshIfShown("settings");
                }
            });
            javafx.scene.layout.HBox row = new javafx.scene.layout.HBox(10, name, remove);
            row.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
            list.getChildren().add(row);
        }
        list.setPadding(new javafx.geometry.Insets(8, 0, 0, 0));
        return list;
    }

    private Label help(String key) {
        Label l = new Label(app.text(key));
        l.setWrapText(true);
        l.getStyleClass().add("field-help");
        return l;
    }
}
