package com.revolkov.vault;

import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.service.AccountMask;
import com.revolkov.vault.service.AppLog;
import com.revolkov.vault.service.PasswordStorage;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.input.Clipboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.robot.Robot;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.util.Duration;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Preenchimento em OUTROS programas (fora do navegador), por atalho global.
 *
 * <p>Como funciona, sem instalar nada e sem código nativo:
 * <ol>
 *   <li>O atalho fica registrado nos atalhos de teclado do GNOME, com um
 *       comando que só cria um arquivo vazio (autotype.request) na pasta do
 *       cofre. O app, aberto (mesmo minimizado ou bloqueado), vigia essa
 *       pasta e abre a janelinha de busca.</li>
 *   <li>A pessoa escolhe a credencial. A janelinha some e o foco volta ao
 *       programa de antes.</li>
 *   <li>O app cola o usuário, aperta Tab e cola a senha (teclado simulado do
 *       próprio JavaFX). Colar, e não "digitar" letra por letra, funciona em
 *       qualquer layout de teclado (ABNT2, US...). A área de transferência vai
 *       marcada para os gerenciadores de histórico não guardarem, e o que
 *       havia nela antes volta no fim.</li>
 * </ol>
 * Limites: precisa do app aberto; terminais costumam colar com Ctrl+Shift+V,
 * então não recebem. Por ora, só GNOME (Linux); em outro ambiente a pessoa
 * pode ligar o mesmo comando num atalho do próprio sistema.
 */
final class AutoType {

    /** O que o preenchimento precisa do app. */
    interface Host {
        boolean vaultOpen();

        List<PasswordEntry> entries();

        boolean writeSecretToClipboard(String value);

        void styleScene(Scene scene);

        void showMainWindow();

        String text(String key, Object... args);
    }

    static final String REQUEST_FILE = "autotype.request";
    private static final String GNOME_SCHEMA = "org.gnome.settings-daemon.plugins.media-keys";
    private static final String GNOME_PATH =
            "/org/gnome/settings-daemon/plugins/media-keys/custom-keybindings/revolkov-vault-autotype/";

    private final Host host;
    private Thread watcher;
    private Stage picker;

    AutoType(Host host) {
        this.host = host;
    }

    // ------------------------------------------------------------------
    // Atalho global (GNOME)
    // ------------------------------------------------------------------

    /** Linux com GNOME e gsettings: dá para registrar o atalho sozinho. */
    static boolean gnomeAvailable() {
        if (!System.getProperty("os.name", "").startsWith("Linux")) {
            return false;
        }
        String desktop = String.valueOf(System.getenv("XDG_CURRENT_DESKTOP")).toUpperCase(Locale.ROOT);
        return desktop.contains("GNOME") && run("gsettings", "list-keys", GNOME_SCHEMA) != null;
    }

    /** O comando que o atalho executa: só cria o arquivo-pedido na pasta do cofre. */
    static String triggerCommand() {
        Path file = PasswordStorage.defaultDirectory().resolve(REQUEST_FILE).toAbsolutePath();
        return "touch \"" + file.toString().replace("\"", "\\\"") + "\"";
    }

    /** Registra (ou atualiza) o atalho no GNOME. false se não deu. */
    static boolean registerGnome(KeyCombination keys, String name) {
        String accel = Shortcuts.gnomeAccelerator(keys).orElse(null);
        if (accel == null) {
            return false;
        }
        String current = run("gsettings", "get", GNOME_SCHEMA, "custom-keybindings");
        if (current == null) {
            return false;
        }
        List<String> paths = parseList(current);
        if (!paths.contains(GNOME_PATH)) {
            paths.add(GNOME_PATH);
            if (run("gsettings", "set", GNOME_SCHEMA, "custom-keybindings", formatList(paths)) == null) {
                return false;
            }
        }
        String relocatable = GNOME_SCHEMA + ".custom-keybinding:" + GNOME_PATH;
        return run("gsettings", "set", relocatable, "name", name) != null
                && run("gsettings", "set", relocatable, "command", triggerCommand()) != null
                && run("gsettings", "set", relocatable, "binding", accel) != null;
    }

    /** Tira o atalho do GNOME, sem mexer nos outros atalhos da pessoa. */
    static void unregisterGnome() {
        String current = run("gsettings", "get", GNOME_SCHEMA, "custom-keybindings");
        if (current == null) {
            return;
        }
        List<String> paths = parseList(current);
        if (paths.remove(GNOME_PATH)) {
            run("gsettings", "set", GNOME_SCHEMA, "custom-keybindings", formatList(paths));
        }
        String relocatable = GNOME_SCHEMA + ".custom-keybinding:" + GNOME_PATH;
        for (String key : List.of("name", "command", "binding")) {
            run("gsettings", "reset", relocatable, key);
        }
    }

    /** "@as []" ou "['/a/', '/b/']" → lista. */
    static List<String> parseList(String gvariant) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("'([^']*)'").matcher(gvariant);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    static String formatList(List<String> paths) {
        if (paths.isEmpty()) {
            return "@as []";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < paths.size(); i++) {
            sb.append(i == 0 ? "'" : ", '").append(paths.get(i)).append('\'');
        }
        return sb.append(']').toString();
    }

    /** Roda um comando curto; a saída, ou null se falhou. */
    private static String run(String... command) {
        try {
            Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            if (!p.waitFor(5, TimeUnit.SECONDS) || p.exitValue() != 0) {
                AppLog.fine("comando falhou: " + command[0] + " " + (command.length > 1 ? command[1] : ""), null);
                return null;
            }
            return out.strip();
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Pedido vindo do atalho
    // ------------------------------------------------------------------

    /** Começa a vigiar a pasta do cofre (uma vez só). */
    synchronized void startWatching() {
        if (watcher != null) {
            return;
        }
        Path dir = PasswordStorage.defaultDirectory();
        watcher = new Thread(() -> watch(dir), "autotype-watch");
        watcher.setDaemon(true);
        watcher.start();
    }

    synchronized void stopWatching() {
        if (watcher != null) {
            watcher.interrupt();
            watcher = null;
        }
    }

    private void watch(Path dir) {
        try (WatchService ws = FileSystems.getDefault().newWatchService()) {
            Files.createDirectories(dir);
            Files.deleteIfExists(dir.resolve(REQUEST_FILE)); // pedido velho não abre a janela
            dir.register(ws, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY);
            while (!Thread.currentThread().isInterrupted()) {
                WatchKey key = ws.take();
                boolean requested = false;
                for (WatchEvent<?> ev : key.pollEvents()) {
                    if (ev.context() instanceof Path p && p.toString().equals(REQUEST_FILE)) {
                        requested = true;
                    }
                }
                key.reset();
                if (requested) {
                    Files.deleteIfExists(dir.resolve(REQUEST_FILE)); // o próximo toque cria de novo
                    // Lido AGORA, antes da janelinha abrir: é o título do programa onde a pessoa estava.
                    String title = activeWindowTitle();
                    Platform.runLater(() -> showPicker(title));
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            AppLog.plain("preenchimento: não deu para vigiar a pasta do cofre", e);
        }
    }

    // ------------------------------------------------------------------
    // Janelinha de busca
    // ------------------------------------------------------------------

    /**
     * Título da janela ativa (X11, via xprop, que vem no Ubuntu). Num navegador
     * costuma ter o nome do site ("GitHub – Mozilla Firefox"). "" se não deu.
     */
    static String activeWindowTitle() {
        String root = run("xprop", "-root", "_NET_ACTIVE_WINDOW");
        if (root == null) {
            return "";
        }
        Matcher id = Pattern.compile("(0x[0-9a-fA-F]+)").matcher(root);
        if (!id.find()) {
            return "";
        }
        String name = run("xprop", "-id", id.group(1), "_NET_WM_NAME");
        if (name == null) {
            return "";
        }
        Matcher m = Pattern.compile("= \"(.*)\"$").matcher(name);
        return m.find() ? m.group(1) : "";
    }

    /**
     * Quanto a credencial combina com o título da janela: 2 = o nome do
     * serviço aparece no título; 1 = o nome do site (github de
     * github.com) aparece; 0 = nada.
     */
    static int titleScore(PasswordEntry e, String title) {
        if (title == null || title.isBlank()) {
            return 0;
        }
        String t = title.toLowerCase(Locale.ROOT);
        String service = e.getService().toLowerCase(Locale.ROOT).strip();
        if (service.length() >= 3 && t.contains(service)) {
            return 2;
        }
        String site = siteName(e.getUrl());
        return site.length() >= 3 && t.replace(" ", "").contains(site) ? 1 : 0;
    }

    /** "https://accounts.google.com/x" → "google"; "nubank.com.br" → "nubank". */
    static String siteName(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        String host = url.strip().toLowerCase(Locale.ROOT).replaceFirst("^[a-z]+://", "");
        int cut = host.indexOf('/');
        host = cut >= 0 ? host.substring(0, cut) : host;
        String[] parts = host.split("\\.");
        List<String> generic = List.of("www", "com", "br", "org", "net", "co", "uk", "io", "app", "gov", "edu");
        for (int i = parts.length - 1; i >= 0; i--) {
            if (!generic.contains(parts[i]) && i < parts.length - 1) {
                return parts[i];
            }
        }
        return parts.length > 0 ? parts[0] : "";
    }

    void showPicker() {
        showPicker("");
    }

    void showPicker(String windowTitle) {
        if (picker != null) {
            picker.hide();
        }
        Stage stage = new Stage(StageStyle.TRANSPARENT);
        stage.setAlwaysOnTop(true);
        stage.setTitle(host.text("autotype.title"));
        VBox root = new VBox(10);
        root.getStyleClass().add("autotype-popup");
        root.setPrefWidth(520);

        Label heading = new Label(host.text("autotype.title"));
        heading.getStyleClass().add("autotype-heading");

        if (!host.vaultOpen()) {
            Label locked = new Label(host.text("autotype.locked"));
            locked.setWrapText(true);
            locked.getStyleClass().add("detail-value");
            Button open = new Button(host.text("autotype.unlock"));
            open.getStyleClass().add("button-primary");
            open.setOnAction(e -> {
                stage.hide();
                host.showMainWindow();
            });
            root.getChildren().addAll(heading, locked, open);
        } else {
            buildSearch(stage, root, heading, windowTitle);
        }

        Scene scene = new Scene(root);
        scene.setFill(Color.TRANSPARENT);
        host.styleScene(scene);
        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                stage.hide();
            }
        });
        stage.setScene(scene);
        // Clicou em outro lugar: some, como um menu.
        stage.focusedProperty().addListener((o, was, now) -> {
            if (was && !now) {
                stage.hide();
            }
        });
        picker = stage;
        stage.show();
        stage.centerOnScreen();
        stage.toFront();
        stage.requestFocus();
    }

    private void buildSearch(Stage stage, VBox root, Label heading, String windowTitle) {
        TextField search = new TextField();
        search.setPromptText(host.text("vault.search"));
        FilteredList<PasswordEntry> filtered = new FilteredList<>(
                FXCollections.observableArrayList(host.entries().stream().filter(e -> !e.isNote()).toList()));
        SortedList<PasswordEntry> sorted = new SortedList<>(filtered,
                Comparator.comparing((PasswordEntry e) -> -titleScore(e, windowTitle))
                        .thenComparing(e -> !e.isFavorite())
                        .thenComparing(e -> e.getService().toLowerCase(Locale.ROOT)));
        long matches = host.entries().stream().filter(e -> !e.isNote() && titleScore(e, windowTitle) > 0).count();
        if (matches > 0) {
            heading.setText(host.text("autotype.for", windowTitle));
        }
        ListView<PasswordEntry> list = new ListView<>(sorted);
        list.getStyleClass().add("credential-list");
        list.setPrefHeight(300);
        list.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(PasswordEntry e, boolean empty) {
                super.updateItem(e, empty);
                if (empty || e == null) {
                    setGraphic(null);
                    setText(null);
                    return;
                }
                Label name = new Label(e.getService());
                name.getStyleClass().add("cell-name");
                Label acc = new Label(AccountMask.mask(e.getAccount()));
                acc.getStyleClass().add("cell-account");
                VBox texts = new VBox(1, name, acc);
                HBox row = new HBox(10, Widgets.avatar(e, "monogram"), texts);
                row.setAlignment(Pos.CENTER_LEFT);
                setGraphic(row);
                setText(null);
            }
        });
        Label empty = new Label(host.text("autotype.empty"));
        empty.getStyleClass().add("empty-hint");
        list.setPlaceholder(empty);

        search.textProperty().addListener((o, a, t) -> {
            String q = t.strip().toLowerCase(Locale.ROOT);
            filtered.setPredicate(e -> q.isEmpty()
                    || e.getService().toLowerCase(Locale.ROOT).contains(q)
                    || e.getAccount().toLowerCase(Locale.ROOT).contains(q)
                    || e.getUrl().toLowerCase(Locale.ROOT).contains(q));
            list.getSelectionModel().selectFirst();
        });
        list.getSelectionModel().selectFirst();

        Runnable both = () -> choose(stage, list.getSelectionModel().getSelectedItem(), true);
        Runnable onlyPassword = () -> choose(stage, list.getSelectionModel().getSelectedItem(), false);
        // Setas e Enter funcionam com o foco na busca, sem precisar ir à lista.
        search.setOnKeyPressed(e -> {
            switch (e.getCode()) {
                case DOWN -> { list.getSelectionModel().selectNext(); list.scrollTo(list.getSelectionModel().getSelectedIndex()); e.consume(); }
                case UP -> { list.getSelectionModel().selectPrevious(); list.scrollTo(list.getSelectionModel().getSelectedIndex()); e.consume(); }
                case ENTER -> { (e.isShiftDown() ? onlyPassword : both).run(); e.consume(); }
                default -> { }
            }
        });
        list.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) {
                (e.isShiftDown() ? onlyPassword : both).run();
                e.consume();
            }
        });
        list.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                both.run();
            }
        });

        Label hint = new Label(host.text("autotype.hint"));
        hint.setWrapText(true);
        hint.getStyleClass().add("field-help");
        VBox.setVgrow(list, Priority.ALWAYS);
        root.getChildren().addAll(heading, search, list, hint);
        Platform.runLater(search::requestFocus);
    }

    // ------------------------------------------------------------------
    // Colar no programa de antes
    // ------------------------------------------------------------------

    private void choose(Stage stage, PasswordEntry e, boolean withAccount) {
        if (e == null) {
            return;
        }
        stage.hide();
        String account = e.getAccount();
        String password = e.getPassword();
        Clipboard clipboard = Clipboard.getSystemClipboard();
        String previous = clipboard.hasString() ? clipboard.getString() : null;
        Robot robot = new Robot();
        List<KeyFrame> steps = new ArrayList<>();
        // Espera o foco voltar à janela de antes.
        double t = 350;
        if (withAccount && !account.isEmpty()) {
            steps.add(new KeyFrame(Duration.millis(t), a -> host.writeSecretToClipboard(account)));
            steps.add(new KeyFrame(Duration.millis(t += 60), a -> paste(robot)));
            steps.add(new KeyFrame(Duration.millis(t += 160), a -> press(robot, KeyCode.TAB)));
            t += 80;
        }
        steps.add(new KeyFrame(Duration.millis(t), a -> host.writeSecretToClipboard(password)));
        steps.add(new KeyFrame(Duration.millis(t += 60), a -> paste(robot)));
        // Dá tempo do programa ler a área de transferência antes de devolver o conteúdo de antes.
        steps.add(new KeyFrame(Duration.millis(t + 900), a -> restore(clipboard, previous, password)));
        Timeline timeline = new Timeline(steps.toArray(KeyFrame[]::new));
        timeline.play();
    }

    private static void paste(Robot robot) {
        robot.keyPress(KeyCode.CONTROL);
        robot.keyPress(KeyCode.V);
        robot.keyRelease(KeyCode.V);
        robot.keyRelease(KeyCode.CONTROL);
    }

    private static void press(Robot robot, KeyCode code) {
        robot.keyPress(code);
        robot.keyRelease(code);
    }

    private static void restore(Clipboard clipboard, String previous, String password) {
        try {
            String now = clipboard.hasString() ? clipboard.getString() : null;
            if (now != null && !now.equals(password)) {
                return; // a pessoa já copiou outra coisa: não mexe
            }
            if (previous != null) {
                javafx.scene.input.ClipboardContent c = new javafx.scene.input.ClipboardContent();
                c.putString(previous);
                clipboard.setContent(c);
            } else {
                clipboard.clear();
            }
        } catch (RuntimeException e) {
            AppLog.plain("preenchimento: não deu para restaurar a área de transferência", e);
        }
    }

    /** Para o Region da Ajuda/Configurações: o comando para ligar à mão em outro ambiente. */
    static Region manualCommandNote(Host host) {
        Label l = new Label(host.text("autotype.manual", triggerCommand()));
        l.setWrapText(true);
        l.getStyleClass().add("field-help");
        return l;
    }
}
