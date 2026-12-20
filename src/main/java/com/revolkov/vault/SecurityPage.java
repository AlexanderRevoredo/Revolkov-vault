package com.revolkov.vault;

import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.service.AccountMask;
import com.revolkov.vault.service.AppLog;
import com.revolkov.vault.service.LeakCheckSummary;
import com.revolkov.vault.service.PasswordStorage;
import com.revolkov.vault.service.SecurityReport;
import com.revolkov.vault.service.UserPreferences;
import com.revolkov.vault.ui.AppIcons;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Página "Segurança", em duas abas:
 *
 *  - "Senhas e vazamentos": card principal com o RESULTADO da última
 *    verificação completa (estado, data, próxima ação e, se houver, as
 *    credenciais afetadas) + card lateral "Agendamento". "Verificar senhas"
 *    é o único botão primário da página. A explicação técnica fica
 *    recolhida em "Como sua privacidade é protegida".
 *  - "Acesso e recuperação": senha mestre e frase de recuperação. Sem
 *    frase configurada, o título da aba ganha um aviso.
 *
 * O resultado vem do resumo gravado DENTRO do cofre (ver
 * LeakCheckSummary), então data e resultado sempre andam juntos.
 *
 * Um objeto só por janela (o MainApp guarda): build() refaz a página, e o
 * objeto lembra a aba aberta por último e os cards que refreshResult()
 * atualiza enquanto uma verificação roda.
 */
final class SecurityPage {

    private final AppContext app;
    private final LeakCheckState leak;

    // O card de resultado (refeito por refreshResult), a lista "Precisam de
    // atenção", a aba aberta por último e o modo de verificação
    // (nunca/manual/semanal/mensal) como propriedade, para o botão
    // "Verificar senhas" e o card reagirem quando o modo muda.
    private VBox resultBox;
    private VBox attentionBox;
    private int tabIndex;
    private final StringProperty mode = new SimpleStringProperty(UserPreferences.loadLeakCheckMode());

    SecurityPage(AppContext app, LeakCheckState leak) {
        this.app = app;
        this.leak = leak;
    }

    Region build() {
        // O TabPane padrão calcula a altura do conteúdo SEM saber a largura: um
        // texto que quebra em várias linhas ("Como sua privacidade é protegida")
        // recebia altura de uma linha só e sumia. Aqui ele declara que a altura
        // depende da largura (content bias) e mede a aba selecionada com a
        // largura de verdade — a VBox e a ScrollPane de fora passam a perguntar
        // a altura certa.
        TabPane tabs = new TabPane() {
            @Override
            public javafx.geometry.Orientation getContentBias() {
                return javafx.geometry.Orientation.HORIZONTAL;
            }

            @Override
            protected double computePrefHeight(double width) {
                double base = super.computePrefHeight(width);
                Tab sel = getSelectionModel().getSelectedItem();
                if (width <= 0 || sel == null || !(sel.getContent() instanceof Region content)) {
                    return base;
                }
                Node header = lookup(".tab-header-area");
                Node area = lookup(".tab-content-area");
                Insets areaInsets = area instanceof Region r ? r.getInsets() : Insets.EMPTY;
                double inner = width - snappedLeftInset() - snappedRightInset()
                        - areaInsets.getLeft() - areaInsets.getRight();
                double needed = snappedTopInset() + snappedBottomInset()
                        + (header == null ? 0 : header.prefHeight(-1))
                        + areaInsets.getTop() + areaInsets.getBottom()
                        // Conteúdo com largura máxima (CSS) quebra o texto nessa largura.
                        + content.prefHeight(Math.min(inner, content.maxWidth(-1)));
                return needed; // só a aba aberta: a curta não herda a altura da longa
            }
        };
        tabs.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> tabs.requestLayout());
        tabs.getStyleClass().add("security-tabs");
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);

        Tab leaks = new Tab(app.text("security.tab.leaks"), leaksTab());
        Tab access = new Tab(app.text("security.tab.access"), accessTab());
        PasswordStorage storage = app.storage();
        if (storage != null && !storage.hasRecoveryPhrase()) {
            Node warn = AppIcons.icon(AppIcons.WARNING, 15, "app-icon-warning");
            access.setGraphic(warn);
            access.setTooltip(new Tooltip(app.text("security.tab.access.warning")));
        }
        tabs.getTabs().addAll(leaks, access);
        // Gerar/remover a frase reconstrói a página: volta para a mesma aba.
        tabs.getSelectionModel().select(Math.min(tabIndex, 1));
        tabs.getSelectionModel().selectedIndexProperty().addListener((o, a, i) -> tabIndex = i.intValue());

        VBox box = app.pageBody();
        box.getStyleClass().add("security-page");
        box.getChildren().addAll(tabs, Widgets.screenReaderLabel(app.text("security.tabs.name"), tabs));
        return box;
    }

    private Region leaksTab() {
        // --- Card principal: resultado ---
        resultBox = new VBox(8);
        refreshResult();

        Button checkAll = new Button(app.text("leakcheck.checkall"));
        checkAll.getStyleClass().add("button-primary");
        checkAll.setOnAction(e -> app.checkLeaks(List.copyOf(app.entries())));
        // Desabilitado com a verificação desligada OU enquanto uma já roda —
        // sem isso, dois cliques disparavam duas varreduras em paralelo.
        checkAll.disableProperty().bind(Bindings.createBooleanBinding(
                () -> "never".equals(mode.get()) || leak.running.get(),
                mode, leak.running));

        VBox resultCard = new VBox(12, cardTitle(app.text("leakcheck.card.title")), resultBox, new HBox(checkAll));
        resultCard.getStyleClass().addAll("detail-card", "security-card");

        // --- Card lateral: agendamento ---
        ComboBox<String> modeBox = new ComboBox<>();
        modeBox.getItems().addAll("never", "manual", "weekly", "monthly");
        modeBox.setConverter(new StringConverter<>() {
            @Override public String toString(String m) {
                return m == null ? "" : app.text("leakcheck.mode." + m);
            }
            @Override public String fromString(String s) { return "never"; }
        });
        modeBox.setValue(mode.get());
        modeBox.setMaxWidth(Double.MAX_VALUE);
        Label modeHelp = new Label(app.text("leakcheck.schedule.help." + mode.get()));
        modeHelp.setWrapText(true);
        modeHelp.getStyleClass().add("field-help");
        modeBox.valueProperty().addListener((o, a, v) -> {
            if (v != null) {
                UserPreferences.saveLeakCheckMode(v);
                mode.set(v);
                modeHelp.setText(app.text("leakcheck.schedule.help." + v));
                refreshResult(); // "próxima ação" depende do modo
            }
        });
        Label autosave = new Label(app.text("leakcheck.schedule.autosave"));
        autosave.setWrapText(true);
        autosave.getStyleClass().add("security-autosave");

        Label scheduleTitle = cardTitle(app.text("leakcheck.schedule.title"));
        scheduleTitle.setLabelFor(modeBox); // o leitor de tela anuncia o seletor como "Agendamento"
        VBox scheduleCard = new VBox(10, scheduleTitle, modeBox, modeHelp, autosave);
        scheduleCard.getStyleClass().addAll("detail-card", "security-card");

        // --- Privacidade: uma frase sempre visível + detalhe técnico recolhido ---
        Label privacyShort = new Label(app.text("leakcheck.privacy.short"));
        privacyShort.setWrapText(true);
        privacyShort.getStyleClass().add("field-help");
        Label privacyLong = new Label(app.text("leakcheck.explanation"));
        privacyLong.setWrapText(true);
        privacyLong.getStyleClass().addAll("field-help", "disclosure-body");
        privacyLong.setVisible(false);
        privacyLong.setManaged(false);
        // Botão "mostrar/ocultar" + texto na própria VBox, em vez de TitledPane:
        // o TitledPane calculava a altura do conteúdo para UMA linha (antes de
        // saber a largura) e, com o texto quebrando em duas, não mostrava nada.
        Button privacyToggle = new Button(app.text("leakcheck.privacy.title"));
        privacyToggle.getStyleClass().add("disclosure");
        privacyToggle.setGraphic(AppIcons.disclosureArrow(false));
        privacyToggle.setOnAction(e -> {
            boolean open = !privacyLong.isVisible();
            privacyLong.setVisible(open);
            privacyLong.setManaged(open);
            privacyToggle.setGraphic(AppIcons.disclosureArrow(open));
            // A ScrollPane da página não refaz o layout sozinha quando o
            // conteúdo cresce: sem isto o texto aberto ficava espremido.
            for (javafx.scene.Parent p = privacyToggle.getParent(); p != null; p = p.getParent()) {
                if (p instanceof ScrollPane scroll) {
                    scroll.requestLayout();
                    if (scroll.getContent() instanceof javafx.scene.Parent c) {
                        c.requestLayout();
                    }
                }
            }
        });
        privacyToggle.setAccessibleRole(javafx.scene.AccessibleRole.TOGGLE_BUTTON);

        // --- Card "Precisam de atenção": vazadas, reutilizadas e fracas ---
        attentionBox = new VBox(14);
        refreshAttentionList();
        VBox attentionCard = new VBox(12, cardTitle(app.text("attention.title")), attentionBox);
        attentionCard.getStyleClass().addAll("detail-card", "security-card");

        return new VBox(16, responsiveRow(resultCard, scheduleCard, 720), attentionCard,
                new VBox(8, privacyShort, new VBox(6, privacyToggle, privacyLong)));
    }

    /**
     * Lista "Precisam de atenção": três grupos, cada credencial clicável
     * (abre em Meu cofre).
     *   - Vazadas: do resumo da última verificação completa (LeakCheckSummary),
     *     gravado no cofre — continua aqui depois de reabrir o app;
     *   - Reutilizadas e fracas: calculadas na hora, sem internet (SecurityReport).
     */
    private void refreshAttentionList() {
        if (attentionBox == null) {
            return;
        }
        attentionBox.getChildren().clear();
        PasswordStorage storage = app.storage();
        List<PasswordEntry> entries = app.entries();
        Optional<LeakCheckSummary> summary = storage == null ? Optional.empty() : storage.leakCheckSummary();
        List<PasswordEntry> pwned = summary.map(s -> entries.stream().filter(s::affects)
                .sorted(Comparator.comparing(e -> e.getService().toLowerCase(Locale.ROOT))).toList())
                .orElse(List.of());
        List<List<PasswordEntry>> reused = SecurityReport.reused(entries);
        List<PasswordEntry> weak = SecurityReport.weak(entries, app.strengthEvaluator());

        if (pwned.isEmpty() && reused.isEmpty() && weak.isEmpty()) {
            Label ok = new Label(summary.isPresent() ? app.text("attention.none") : app.text("attention.none.unchecked"));
            ok.setWrapText(true);
            ok.getStyleClass().add("field-help");
            attentionBox.getChildren().add(ok);
            return;
        }
        if (!pwned.isEmpty()) {
            attentionBox.getChildren().add(attentionGroup(app.text("attention.pwned", pwned.size()),
                    app.text("attention.pwned.help"), List.of(pwned)));
        }
        if (summary.isPresent() && summary.get().pwned() > pwned.size()) {
            Label gone = new Label(app.text("leakcheck.affected.changed"));
            gone.setWrapText(true);
            gone.getStyleClass().add("field-help");
            attentionBox.getChildren().add(gone);
        }
        if (!reused.isEmpty()) {
            int count = reused.stream().mapToInt(List::size).sum();
            attentionBox.getChildren().add(attentionGroup(app.text("attention.reused", count, reused.size()),
                    app.text("attention.reused.help"), reused));
        }
        if (!weak.isEmpty()) {
            attentionBox.getChildren().add(attentionGroup(app.text("attention.weak", weak.size()),
                    app.text("attention.weak.help"), List.of(weak)));
        }
    }

    /** Um grupo da lista: título com contagem, explicação curta e as credenciais (subgrupos separados). */
    private Region attentionGroup(String title, String help, List<List<PasswordEntry>> groups) {
        Label t = new Label(title);
        t.getStyleClass().add("field-label");
        Label h = new Label(help);
        h.setWrapText(true);
        h.getStyleClass().add("field-help");
        VBox box = new VBox(4, t, h);
        for (int i = 0; i < groups.size(); i++) {
            VBox list = new VBox(2);
            groups.get(i).forEach(e -> list.getChildren().add(affectedRow(e)));
            if (groups.size() > 1) {
                Label same = new Label(app.text("attention.reused.group", i + 1));
                same.getStyleClass().add("attention-subgroup");
                box.getChildren().add(same);
            }
            box.getChildren().add(list);
        }
        return box;
    }

    private Region accessTab() {
        // --- Senha mestre ---
        Label masterDesc = new Label(app.text("security.master.desc"));
        masterDesc.setWrapText(true);
        Button change = new Button(app.text("security.changepw.button"));
        change.getStyleClass().add("button-outline");
        change.setOnAction(e -> app.changeMasterPassword());
        VBox master = new VBox(10, cardTitle(app.text("security.master.title")), masterDesc, new HBox(change));
        master.getStyleClass().addAll("detail-card", "security-card");

        // --- Frase de recuperação ---
        PasswordStorage storage = app.storage();
        boolean hasPhrase = storage != null && storage.hasRecoveryPhrase();
        Label status = new Label(hasPhrase ? app.text("security.recovery.status.on") : app.text("security.recovery.status.off"));
        status.getStyleClass().add(hasPhrase ? "status-success" : "recovery-off");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox head = new HBox(10, cardTitle(app.text("security.recovery.title")), spacer, status);
        head.setAlignment(Pos.CENTER_LEFT);

        Label recoveryDesc = new Label(app.text("security.recovery.desc"));
        recoveryDesc.setWrapText(true);
        Button recoveryBtn;
        if (hasPhrase) {
            recoveryBtn = new Button(app.text("security.recovery.manage"));
            recoveryBtn.getStyleClass().add("button-outline");
            recoveryBtn.setOnAction(e -> manageRecovery());
        } else {
            recoveryBtn = new Button(app.text("security.recovery.setup"));
            recoveryBtn.getStyleClass().add("button-primary");
            recoveryBtn.setOnAction(e -> generateRecoveryPhrase(app.text("confirm.header.recovery.setup")));
        }
        VBox recovery = new VBox(10, head, recoveryDesc, new HBox(recoveryBtn));
        recovery.getStyleClass().addAll("detail-card", "security-card");

        VBox box = new VBox(16, master, recovery);
        box.getStyleClass().add("security-access");
        return box;
    }

    private static Label cardTitle(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("security-card-title");
        return l;
    }

    /**
     * Dois cards lado a lado (o principal cresce, o lateral tem largura fixa)
     * que viram uma coluna quando a largura disponível cai abaixo do limite.
     */
    private static Region responsiveRow(Region main, Region side, double breakpoint) {
        side.setPrefWidth(270);
        side.setMinWidth(230);
        HBox.setHgrow(main, Priority.ALWAYS);
        main.setMaxWidth(Double.MAX_VALUE);
        HBox row = new HBox(16);
        VBox column = new VBox(16);
        // A altura depende da largura (textos que quebram linha). O StackPane
        // padrão media a coluna sem a largura e cortava o texto com "...".
        StackPane host = new StackPane(row) {
            @Override
            public javafx.geometry.Orientation getContentBias() {
                return javafx.geometry.Orientation.HORIZONTAL;
            }

            @Override
            protected double computePrefHeight(double width) {
                if (width <= 0 || getChildren().isEmpty()) {
                    return super.computePrefHeight(width);
                }
                double inner = width - snappedLeftInset() - snappedRightInset();
                return snappedTopInset() + snappedBottomInset() + getChildren().get(0).prefHeight(inner);
            }

            @Override
            protected double computeMinHeight(double width) {
                return computePrefHeight(width);
            }
        };
        row.getChildren().setAll(main, side);
        host.widthProperty().addListener((o, a, w) -> {
            boolean narrow = w.doubleValue() < breakpoint;
            if (narrow && host.getChildren().get(0) == row) {
                row.getChildren().clear();
                side.setMaxWidth(Double.MAX_VALUE);
                column.getChildren().setAll(main, side);
                host.getChildren().setAll(column);
            } else if (!narrow && host.getChildren().get(0) == column) {
                column.getChildren().clear();
                side.setMaxWidth(Region.USE_PREF_SIZE);
                row.getChildren().setAll(main, side);
                host.getChildren().setAll(row);
            }
        });
        return host;
    }

    /**
     * Refaz o conteúdo do card "Última verificação": estado em destaque,
     * data e quantidade, próxima ação e — se houver vazamentos — a lista das
     * credenciais afetadas, cada uma abrindo a credencial em "Meu cofre".
     * Chamado também pela verificação em andamento (progresso, fim, falha).
     */
    void refreshResult() {
        if (resultBox == null) {
            return;
        }
        PasswordStorage storage = app.storage();
        Optional<LeakCheckSummary> found = storage == null ? Optional.empty() : storage.leakCheckSummary();
        Label state = new Label();
        state.setWrapText(true);
        Label detail = new Label();
        detail.setWrapText(true);
        detail.getStyleClass().add("field-help");
        Label next = new Label();
        next.setWrapText(true);
        next.getStyleClass().add("security-next");
        List<Node> extra = new ArrayList<>();

        if (leak.running.get()) {
            // Em andamento: "Verificando 12 de 40 senhas…", barra e Cancelar.
            state.textProperty().bind(Bindings.createStringBinding(
                    () -> app.text("leakcheck.state.progress", leak.progressDone.get(), leak.progressTotal.get()),
                    leak.progressDone, leak.progressTotal));
            state.getStyleClass().add("security-state");
            ProgressBar bar = new ProgressBar();
            bar.progressProperty().bind(Bindings.createDoubleBinding(
                    () -> leak.progressTotal.get() == 0 ? 0 : (double) leak.progressDone.get() / leak.progressTotal.get(),
                    leak.progressDone, leak.progressTotal));
            bar.setMaxWidth(Double.MAX_VALUE);
            bar.getStyleClass().add("leak-progress");
            Button cancel = new Button(app.text("leakcheck.cancel"));
            cancel.getStyleClass().add("button-secondary");
            cancel.setOnAction(e -> {
                leak.cancelRequested.set(true);
                cancel.setDisable(true);
                cancel.setText(app.text("leakcheck.cancelling"));
            });
            HBox.setHgrow(bar, Priority.ALWAYS);
            HBox row = new HBox(12, bar, cancel);
            row.setAlignment(Pos.CENTER_LEFT);
            extra.add(row);
            next.setText(app.text("leakcheck.state.progress.note"));
        } else {
            if (leak.lastFailedAt > 0) {
                // A última tentativa falhou: isso vem primeiro, e o resultado
                // que aparece embaixo é identificado como ANTERIOR.
                Label failed = new Label(app.text("leakcheck.state.failed", app.dateTime(leak.lastFailedAt)));
                failed.setWrapText(true);
                failed.getStyleClass().add("security-failed");
                resultBox.getChildren().setAll(failed);
            }
            if (found.isEmpty()) {
                state.setText(app.text("leakcheck.state.none"));
                state.getStyleClass().add("security-state");
                next.setText("never".equals(mode.get())
                        ? app.text("leakcheck.state.off.next") : app.text("leakcheck.state.none.next"));
            } else {
                LeakCheckSummary s = found.get();
                detail.setText((leak.lastFailedAt > 0 ? app.text("leakcheck.state.previous") + " " : "")
                        + app.text(s.checked() == 1 ? "leakcheck.state.meta.one" : "leakcheck.state.meta.other",
                        s.checked(), app.dateTime(s.checkedAt())));
                if (!s.anyPwned()) {
                    state.setText(app.text("leakcheck.state.clean"));
                    state.getStyleClass().add("security-state-ok");
                    next.setText(nextCheckText(s));
                    Label note = new Label(app.text("leakcheck.state.clean.note"));
                    note.setWrapText(true);
                    note.getStyleClass().add("field-help");
                    extra.add(note);
                } else {
                    state.setText(app.text(s.pwned() == 1 ? "leakcheck.state.pwned.one" : "leakcheck.state.pwned.other",
                            s.pwned()));
                    state.getStyleClass().add("security-state-pwned");
                    next.setText(app.text("leakcheck.state.pwned.next.list"));
                }
            }
        }
        boolean keepFailure = !leak.running.get() && leak.lastFailedAt > 0;
        if (keepFailure) {
            resultBox.getChildren().add(state);
        } else {
            resultBox.getChildren().setAll(state);
        }
        if (!detail.getText().isEmpty()) {
            resultBox.getChildren().add(detail);
        }
        if (!next.getText().isEmpty()) {
            resultBox.getChildren().add(next);
        }
        resultBox.getChildren().addAll(extra);
        if (attentionBox != null && !leak.running.get()) {
            refreshAttentionList();
        }
    }

    /** Linha clicável (ícone + nome + conta) de uma credencial afetada. */
    private Button affectedRow(PasswordEntry e) {
        Label name = new Label(e.getService());
        name.getStyleClass().add("cell-name");
        VBox text = new VBox(1, name);
        if (!e.getAccount().isBlank()) {
            Label account = new Label(AccountMask.mask(e.getAccount()));
            account.getStyleClass().add("cell-account");
            text.getChildren().add(account);
        }
        HBox content = new HBox(10, app.avatar(e, "monogram"), text);
        content.setAlignment(Pos.CENTER_LEFT);
        Button row = new Button();
        row.setGraphic(content);
        row.getStyleClass().add("affected-row");
        row.setMaxWidth(Double.MAX_VALUE);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setAccessibleText(app.text("leakcheck.affected.open", e.getService()));
        row.setOnAction(ev -> app.openInVault(e));
        return row;
    }

    /** "Próxima ação" quando a última verificação não achou nada. */
    private String nextCheckText(LeakCheckSummary s) {
        long days = switch (mode.get()) {
            case "weekly" -> 7;
            case "monthly" -> 30;
            default -> 0;
        };
        if (days == 0) {
            return "never".equals(mode.get())
                    ? app.text("leakcheck.state.off.next") : app.text("leakcheck.state.clean.next");
        }
        return app.text("leakcheck.next.auto", formatDate(s.checkedAt() + java.time.Duration.ofDays(days).toMillis()));
    }

    private String formatDate(long epochMillis) {
        return java.time.LocalDate
                .ofInstant(java.time.Instant.ofEpochMilli(epochMillis), java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter
                        .ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
                        .withLocale(app.language()));
    }

    /**
     * "Gerenciar recuperação…": as duas ações sobre uma frase JÁ configurada,
     * cada uma com a consequência escrita do lado. Este diálogo É a
     * confirmação — clicar numa das ações executa direto.
     */
    private void manageRecovery() {
        PasswordStorage storage = app.storage();
        if (storage == null || !storage.hasRecoveryPhrase()) {
            return;
        }
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(app.text("security.recovery.manage.title"));
        dialog.setHeaderText(app.text("security.recovery.manage.title"));
        app.styleDialog(dialog);

        String[] choice = {null};
        Button regenerate = new Button(app.text("security.recovery.regenerate"));
        regenerate.getStyleClass().add("button-outline");
        regenerate.setOnAction(e -> {
            choice[0] = "regenerate";
            dialog.close();
        });
        Label regenerateDesc = new Label(app.text("security.recovery.manage.regenerate.desc"));
        regenerateDesc.setWrapText(true);
        regenerateDesc.getStyleClass().add("field-help");

        Button remove = new Button(app.text("security.recovery.remove"));
        remove.getStyleClass().add("button-danger-outline");
        remove.setOnAction(e -> {
            choice[0] = "remove";
            dialog.close();
        });
        Label removeDesc = new Label(app.text("security.recovery.manage.remove.desc"));
        removeDesc.setWrapText(true);
        removeDesc.getStyleClass().add("field-help");

        VBox content = new VBox(14,
                new VBox(6, regenerate, regenerateDesc),
                new Separator(),
                new VBox(6, remove, removeDesc));
        content.setPrefWidth(420);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().getButtonTypes().add(
                new ButtonType(app.text("button.close"), ButtonBar.ButtonData.CANCEL_CLOSE));
        dialog.showAndWait();

        if ("regenerate".equals(choice[0])) {
            generateRecoveryPhrase(app.text("confirm.header.recovery.regenerate"));
        } else if ("remove".equals(choice[0])) {
            if (!app.confirmMasterPassword(app.text("confirm.header.recovery.remove"))) {
                return; // sem a senha mestre, a frase continua como está
            }
            try {
                storage.removeRecoveryPhrase();
                new BackupActions(app).notifyAfterAccessChange();
            } catch (java.io.UncheckedIOException ex) {
                AppLog.plain("falha ao remover a frase de recuperação", ex);
                app.dialogs().error(app.text("security.recovery.failed"));
            }
            app.navigate("security");
        }
    }

    /**
     * Gera (ou REgera, substituindo a anterior) a frase de recuperação do
     * cofre atual. Pede a senha mestre antes: a frase é uma segunda forma
     * PERMANENTE de abrir o cofre, então quem só encontrou o app aberto não
     * pode criar uma para si (nem remover a da pessoa).
     */
    private void generateRecoveryPhrase(String confirmHeader) {
        PasswordStorage storage = app.storage();
        if (storage == null || !app.confirmMasterPassword(confirmHeader)) {
            return;
        }
        List<String> phrase;
        try {
            phrase = storage.generateRecoveryPhrase();
        } catch (java.io.UncheckedIOException ex) {
            AppLog.plain("falha ao gravar a frase de recuperação", ex);
            app.dialogs().error(app.text("security.recovery.failed"));
            return;
        }
        app.showRecoveryPhrase(phrase);
        new BackupActions(app).notifyAfterAccessChange();
        app.navigate("security"); // reconstroi a página pra refletir o novo estado
    }
}
