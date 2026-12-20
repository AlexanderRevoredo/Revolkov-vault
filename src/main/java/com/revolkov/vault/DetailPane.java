package com.revolkov.vault;

import com.revolkov.vault.model.CustomField;
import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.model.PasswordHistoryItem;
import com.revolkov.vault.service.AccountMask;
import com.revolkov.vault.service.LeakCheckSummary;
import com.revolkov.vault.service.PasswordStorage;
import com.revolkov.vault.service.SiteUrl;
import com.revolkov.vault.service.Totp;
import com.revolkov.vault.service.UserPreferences;
import com.revolkov.vault.ui.AppIcons;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.util.List;
import java.util.Optional;

import static com.revolkov.vault.Widgets.detailRow;
import static com.revolkov.vault.Widgets.detailValue;
import static com.revolkov.vault.Widgets.iconButton;
import static com.revolkov.vault.Widgets.tooltipWhenTruncated;

/**
 * Painel direito de "Meu cofre" no modo LEITURA: conta / senha / site /
 * 2FA / campos / notas / senhas anteriores / vazamento / datas, mais as
 * ações (editar, favoritar, duplicar, excluir). Uma nota segura tem um
 * painel próprio, sem senha nem site.
 *
 * Um objeto só por janela (o MainApp guarda): lembra o que a pessoa abriu
 * NESTA credencial (histórico aberto ou revelado, campos ocultos revelados)
 * e o relógio que atualiza o código 2FA. Trocar de credencial ou bloquear
 * o cofre esquece tudo isso (selectionChanged / forget).
 */
final class DetailPane {

    private final AppContext app;
    private final LeakCheckState leak;

    // "Senhas anteriores": de qual credencial o cartão está aberto e de qual
    // foi revelado (com a senha mestre). Outra credencial selecionada =
    // fechado e mascarado de novo.
    private PasswordEntry historyOpenFor;
    private PasswordEntry historyRevealedFor;
    // Campos personalizados ocultos revelados (com a senha mestre) — de qual credencial.
    private PasswordEntry fieldsRevealedFor;
    // E-mail da conta mostrado por inteiro (fica mascarado até a pessoa pedir).
    private PasswordEntry accountRevealedFor;
    // Atualiza o código 2FA a cada segundo enquanto o painel o mostra.
    private Timeline totpTicker;

    DetailPane(AppContext app, LeakCheckState leak) {
        this.app = app;
        this.leak = leak;
    }

    /** Outra credencial selecionada na lista: histórico fechado e campos mascarados de novo. */
    void selectionChanged(PasswordEntry selected) {
        if (selected != historyOpenFor) {
            historyOpenFor = null; // outra credencial: histórico fechado e mascarado
            historyRevealedFor = null;
        }
        if (selected != fieldsRevealedFor) {
            fieldsRevealedFor = null; // campos ocultos voltam a ficar mascarados
        }
        if (selected != accountRevealedFor) {
            accountRevealedFor = null; // e-mail volta a ficar mascarado
        }
    }

    /** O código da credencial anterior para de atualizar (o painel vai ser refeito). */
    void stopTicker() {
        if (totpTicker != null) {
            totpTicker.stop();
            totpTicker = null;
        }
    }

    /** Cofre bloqueado: nada fica aberto nem revelado. */
    void forget() {
        historyOpenFor = null;
        historyRevealedFor = null;
        fieldsRevealedFor = null;
        accountRevealedFor = null;
        stopTicker();
    }

    /** Painel direito no modo LEITURA (conta / senha / site / notas + ações). */
    Region build(PasswordEntry e) {
        Region mono = Widgets.avatar(e, "detail-monogram");
        Label title = new Label(e.getService());
        title.getStyleClass().add("detail-title");
        tooltipWhenTruncated(title);
        Label kind = new Label(app.text(e.isNote() ? "note.kind" : "detail.kind"));
        kind.getStyleClass().add("detail-kind");
        VBox titles = new VBox(2, title, kind);
        titles.setMinWidth(0);
        HBox.setHgrow(titles, Priority.ALWAYS);
        // Hierarquia: "Nova credencial" (barra da página) é o único botão
        // preenchido; "Editar" é secundário neutro; "Mais ações" é só ícone.
        Button editBtn = new Button(app.text("edit.short"));
        editBtn.getStyleClass().add("button-secondary");
        editBtn.setMinWidth(Region.USE_PREF_SIZE);
        editBtn.setOnAction(a -> app.editSelected());
        MenuButton more = new MenuButton();
        more.setGraphic(AppIcons.icon(AppIcons.MORE, 18, "app-icon-dots"));
        more.getStyleClass().add("detail-more");
        more.setTooltip(new Tooltip(app.text("detail.more")));
        more.setAccessibleText(app.text("detail.more"));
        more.setMinWidth(Region.USE_PREF_SIZE);
        MenuItem miDup = new MenuItem(app.text("detail.duplicate"));
        miDup.setOnAction(a -> app.duplicateSelected());
        MenuItem miDel = new MenuItem(app.text("delete.short"));
        miDel.setOnAction(a -> app.deleteSelected());
        more.getItems().addAll(miDup, miDel);
        Button star = iconButton(AppIcons.STAR, app.text(e.isFavorite() ? "favorite.remove" : "favorite.add"),
                () -> app.toggleFavorite(e));
        if (e.isFavorite()) {
            star.setGraphic(AppIcons.icon(AppIcons.STAR, 18, "app-icon-star-on"));
        }
        star.setAccessibleRole(javafx.scene.AccessibleRole.TOGGLE_BUTTON);
        HBox head = new HBox(12, mono, titles, star, editBtn, more);
        head.setAlignment(Pos.CENTER_LEFT);
        if (!e.getTags().isEmpty()) {
            FlowPane chips = new FlowPane(6, 6);
            for (String t : e.getTags()) {
                Button chip = new Button(t);
                chip.getStyleClass().add("tag-chip");
                chip.setTooltip(new Tooltip(app.text("tags.filter.by", t)));
                chip.setOnAction(a -> app.filterByTag(t));
                chips.getChildren().add(chip);
            }
            titles.getChildren().add(chips);
        }
        if (e.isNote()) {
            return noteDetail(e, head);
        }

        boolean revealed = app.isRevealed(e);
        Label pwVal = new Label(revealed ? e.getPassword() : MainApp.MASKED_PASSWORD);
        pwVal.getStyleClass().add(revealed ? "detail-value-mono" : "detail-value");
        if (revealed) {
            tooltipWhenTruncated(pwVal);
        }
        // Mostrar/ocultar: o ícone, a dica e o nome acessível acompanham o estado.
        Button eye = iconButton(revealed ? AppIcons.EYE_OFF : AppIcons.EYE,
                app.text(revealed ? "hide" : "reveal"), app::toggleReveal);
        Button copyPw = new Button(app.text("detail.copy.password"));
        copyPw.getStyleClass().add("button-outline");
        copyPw.setMinWidth(Region.USE_PREF_SIZE);
        copyPw.setOnAction(a -> app.copyPassword(e));

        Button copyAcc = iconButton(AppIcons.COPY, app.text("detail.copy.account"),
                () -> app.copyText(e.getAccount(), app.text("status.login.copied"), false));
        copyAcc.setDisable(e.getAccount().isBlank());
        // E-mail aparece mascarado ("al***@gmail.com"); o olho mostra inteiro.
        // Copiar sempre copia o valor real.
        boolean accountMasked = AccountMask.isEmail(e.getAccount()) && accountRevealedFor != e;
        Button accountEye = null;
        if (AccountMask.isEmail(e.getAccount())) {
            accountEye = iconButton(accountMasked ? AppIcons.EYE : AppIcons.EYE_OFF,
                    app.text(accountMasked ? "account.reveal" : "account.hide"), () -> {
                        accountRevealedFor = accountRevealedFor == e ? null : e;
                        app.showDetail(e);
                    });
        }
        Region accountValue = detailValue(accountMasked ? AccountMask.mask(e.getAccount()) : e.getAccount(), false);

        // "Abrir site" só existe quando o endereço é um http(s) de verdade.
        Optional<java.net.URI> site = SiteUrl.browsable(e.getUrl());
        Button openSite = site.map(uri -> {
            Button b = new Button(app.text("detail.open.site"));
            b.getStyleClass().add("button-secondary");
            b.setMinWidth(Region.USE_PREF_SIZE);
            b.setOnAction(a -> Widgets.openExternal(uri));
            return b;
        }).orElse(null);
        Region siteValue = detailValue(e.getUrl().isBlank() ? app.text("detail.not.informed") : e.getUrl(),
                e.getUrl().isBlank());

        VBox card = new VBox(
                accountEye == null
                        ? detailRow(app.text("account"), accountValue, copyAcc)
                        : detailRow(app.text("account"), accountValue, accountEye, copyAcc),
                new Separator(),
                detailRow(app.text("password"), pwVal, eye, copyPw),
                new Separator(),
                detailRow(app.text("url"), siteValue, openSite));
        if (e.hasTotp() && UserPreferences.loadTotpEnabled()) {
            card.getChildren().addAll(new Separator(), totpRow(e));
        }
        card.getStyleClass().add("detail-card");

        VBox body = new VBox(16, head, card);
        if (!e.getFields().isEmpty()) {
            body.getChildren().add(customFieldsCard(e));
        }
        if (!e.getNotes().isBlank()) {
            Label nt = new Label(app.text("notes"));
            nt.getStyleClass().add("detail-field-label");
            Label nv = new Label(e.getNotes());
            nv.setWrapText(true);
            nv.getStyleClass().add("detail-notes");
            VBox notesCard = new VBox(6, nt, nv);
            notesCard.getStyleClass().add("detail-card");
            body.getChildren().add(notesCard);
        }
        if (!e.getHistory().isEmpty()) {
            body.getChildren().add(historyCard(e));
        }
        body.getChildren().add(leakBanner(e));
        body.getChildren().add(datesLine(e));
        body.getStyleClass().add("detail-body");

        ScrollPane sp = new ScrollPane(body);
        sp.setFitToWidth(true);
        sp.getStyleClass().add("page-scroll");
        return sp;
    }

    /**
     * Faixa com o estado da verificação de vazamentos DESTA senha. Quatro
     * estados bem distintos, cada um com um único ícone:
     *   - encontrada  -> faixa de atenção (âmbar);
     *   - não encontrada / não verificada / falha na consulta -> linha discreta.
     * O texto fala da SENHA, não da conta: aparecer na base do Have I Been Pwned
     * quer dizer que essa sequência de caracteres já vazou em algum lugar, não
     * que este serviço foi invadido.
     */
    private Region leakBanner(PasswordEntry e) {
        Long count = leak.counts.get(e);
        PasswordStorage storage = app.storage();
        Optional<LeakCheckSummary> summary = storage == null ? Optional.empty() : storage.leakCheckSummary();
        boolean pwned;
        long checkedAt;
        if (count != null) {
            pwned = count > 0;
            checkedAt = leak.checkedAtThisSession;
        } else if (summary.isPresent() && summary.get().affects(e)) {
            pwned = true;
            checkedAt = summary.get().checkedAt();
        } else {
            pwned = false;
            checkedAt = 0;
        }

        String icon;
        String styleClass;
        Label headline = new Label();
        VBox texts = new VBox(2, headline);
        if (pwned) {
            icon = AppIcons.WARNING;
            styleClass = "leak-banner-pwned";
            headline.setText(app.text("detail.leak.pwned.title"));
            addLeakLine(texts, app.text("detail.leak.pwned.action"));
            if (count != null && count > 0) {
                addLeakLine(texts, app.text("detail.leak.pwned.count", count));
            }
        } else if (count != null) {
            icon = AppIcons.CHECK;
            styleClass = "leak-banner-clean";
            headline.setText(app.text("detail.leak.clean.title"));
        } else if (leak.lastAttemptFailed) {
            icon = AppIcons.INFO;
            styleClass = "leak-banner-failed";
            headline.setText(app.text("detail.leak.failed.title"));
            addLeakLine(texts, app.text("detail.leak.failed.action"));
        } else {
            icon = AppIcons.INFO;
            styleClass = "leak-banner-unchecked";
            boolean checkingOff = "never".equals(UserPreferences.loadLeakCheckMode());
            headline.setText(checkingOff ? app.text("detail.leak.off.title") : app.text("detail.leak.unchecked.title"));
        }
        if (checkedAt > 0) {
            addLeakLine(texts, app.text("detail.leak.checked.at", app.dateTime(checkedAt)));
        }
        headline.getStyleClass().add("leak-headline");
        headline.setWrapText(true);
        texts.setMinWidth(0);
        HBox.setHgrow(texts, Priority.ALWAYS);
        HBox banner = new HBox(10, AppIcons.icon(icon, 18), texts);
        banner.setAlignment(Pos.TOP_LEFT);
        banner.getStyleClass().addAll("leak-banner", styleClass);
        banner.setAccessibleRole(javafx.scene.AccessibleRole.TEXT);
        banner.setAccessibleText(String.join(" ", texts.getChildren().stream()
                .map(n -> ((Label) n).getText()).toList()));
        return banner;
    }

    /**
     * "Senhas anteriores (N)": recolhido por padrão. Aberto, lista as senhas
     * que esta credencial já teve, mascaradas, com a data em que foram
     * trocadas. Mostrar e copiar pedem a senha mestre, como a senha atual.
     */
    private Region historyCard(PasswordEntry e) {
        boolean open = historyOpenFor == e;
        boolean revealed = open && historyRevealedFor == e;
        Button toggle = new Button(app.text("detail.history.title", e.getHistory().size()));
        toggle.getStyleClass().add("disclosure");
        toggle.setGraphic(AppIcons.disclosureArrow(open));
        toggle.setAccessibleRole(javafx.scene.AccessibleRole.TOGGLE_BUTTON);
        toggle.setOnAction(a -> {
            historyOpenFor = open ? null : e;
            historyRevealedFor = null; // fechar sempre volta a mascarar
            app.showDetail(e);
        });
        VBox card = new VBox(4, toggle);
        card.getStyleClass().addAll("detail-card", "history-card");
        if (!open) {
            return card;
        }
        Label help = new Label(app.text("detail.history.help"));
        help.setWrapText(true);
        help.getStyleClass().add("field-help");
        card.getChildren().add(help);
        List<PasswordHistoryItem> items = e.getHistory();
        for (int i = 0; i < items.size(); i++) {
            PasswordHistoryItem h = items.get(i);
            Label value = new Label(revealed ? h.password() : MainApp.MASKED_PASSWORD);
            value.getStyleClass().add(revealed ? "detail-value-mono" : "detail-value");
            value.setMinWidth(0);
            if (revealed) {
                tooltipWhenTruncated(value);
            }
            Label when = new Label(h.replacedAt() > 0
                    ? app.text("detail.history.replaced", app.dateTime(h.replacedAt()))
                    : app.text("detail.history.replaced.unknown"));
            when.getStyleClass().add("detail-dates");
            VBox texts = new VBox(1, value, when);
            texts.setMinWidth(0);
            HBox.setHgrow(texts, Priority.ALWAYS);
            Button copy = iconButton(AppIcons.COPY, app.text("detail.history.copy"), () -> {
                if (app.confirmMasterPassword(app.text("confirm.header.history.copy"))) {
                    app.copySecret(h.password());
                }
            });
            HBox row = new HBox(10, texts, copy);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add("history-row");
            card.getChildren().addAll(new Separator(), row);
        }
        Button reveal = new Button(app.text(revealed ? "detail.history.hide" : "detail.history.reveal"));
        reveal.getStyleClass().add("button-secondary");
        reveal.setOnAction(a -> {
            if (revealed) {
                historyRevealedFor = null;
            } else if (app.confirmMasterPassword(app.text("confirm.header.history.reveal"))) {
                historyRevealedFor = e;
            } else {
                return;
            }
            app.showDetail(e);
        });
        Button clear = new Button(app.text("detail.history.clear"));
        clear.getStyleClass().add("button-secondary");
        clear.setOnAction(a -> clearHistory(e));
        HBox actions = new HBox(8, reveal, clear);
        actions.getStyleClass().add("history-actions");
        card.getChildren().add(actions);
        return card;
    }

    /**
     * Cartão "Campos personalizados" do painel de detalhes. Ocultos aparecem
     * mascarados; o olho (senha mestre) revela todos os ocultos desta
     * credencial de uma vez. Copiar um oculto pede a senha mestre e limpa a
     * área de transferência depois, como a senha; um visível copia direto.
     */
    private Region customFieldsCard(PasswordEntry e) {
        boolean revealed = fieldsRevealedFor == e;
        Label title = new Label(app.text("fields.title"));
        title.getStyleClass().add("custom-fields-title");
        VBox card = new VBox(title);
        card.getStyleClass().addAll("detail-card", "custom-fields-card");
        for (CustomField f : e.getFields()) {
            boolean masked = f.hidden() && !revealed;
            Label value = new Label(masked ? MainApp.MASKED_PASSWORD : f.value());
            value.getStyleClass().add(f.hidden() && revealed ? "detail-value-mono" : "detail-value");
            value.setMinWidth(0);
            if (!masked) {
                tooltipWhenTruncated(value);
            }
            Button eye = f.hidden() ? iconButton(revealed ? AppIcons.EYE_OFF : AppIcons.EYE,
                    app.text(revealed ? "fields.hide" : "fields.reveal"), () -> {
                        if (fieldsRevealedFor == e) {
                            fieldsRevealedFor = null;
                        } else if (app.confirmMasterPassword(app.text("confirm.header.fields.reveal"))) {
                            fieldsRevealedFor = e;
                        } else {
                            return;
                        }
                        app.showDetail(e);
                    }) : null;
            Button copy = iconButton(AppIcons.COPY, app.text("fields.copy", f.name()), () -> {
                if (!f.hidden()) {
                    app.copyText(f.value(), app.text("fields.copied", f.name()), false);
                } else if (app.confirmMasterPassword(app.text("confirm.header.field.copy", f.name()))) {
                    app.copySecret(f.value());
                }
            });
            copy.setDisable(f.value().isEmpty());
            // Nome ACIMA do valor: nomes de campo costumam ser longos ("Pergunta
            // de segurança") e não cabem na coluna fixa de rótulos do cartão principal.
            Label nameLabel = new Label(f.name());
            nameLabel.getStyleClass().add("detail-field-label");
            nameLabel.setMinWidth(0);
            tooltipWhenTruncated(nameLabel);
            VBox texts = new VBox(2, nameLabel, value);
            texts.setMinWidth(0);
            HBox.setHgrow(texts, Priority.ALWAYS);
            HBox row = new HBox(10, texts);
            if (eye != null) {
                row.getChildren().add(eye);
            }
            row.getChildren().add(copy);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().addAll("detail-row", "custom-field-detail-row");
            if (card.getChildren().size() > 1) {
                card.getChildren().add(new Separator());
            }
            card.getChildren().add(row);
        }
        return card;
    }

    /**
     * Painel de uma NOTA SEGURA: o texto (com copiar), os campos
     * personalizados e as datas. Sem senha, site, 2FA nem verificação de
     * vazamentos.
     */
    private Region noteDetail(PasswordEntry e, Region head) {
        Label label = new Label(app.text("note.text"));
        label.getStyleClass().add("detail-field-label");
        HBox.setHgrow(label, Priority.ALWAYS);
        label.setMaxWidth(Double.MAX_VALUE);
        Button copy = iconButton(AppIcons.COPY, app.text("note.copy"),
                () -> app.copyText(e.getNotes(), app.text("note.copied"), true));
        copy.setDisable(e.getNotes().isEmpty());
        HBox top = new HBox(10, label, copy);
        top.setAlignment(Pos.CENTER_LEFT);
        Label text = new Label(e.getNotes().isEmpty() ? app.text("note.empty") : e.getNotes());
        text.setWrapText(true);
        text.getStyleClass().add(e.getNotes().isEmpty() ? "detail-value-placeholder" : "detail-notes");
        VBox card = new VBox(6, top, text);
        card.getStyleClass().addAll("detail-card", "note-card");
        VBox body = new VBox(16, head, card);
        if (!e.getFields().isEmpty()) {
            body.getChildren().add(customFieldsCard(e));
        }
        body.getChildren().add(datesLine(e));
        body.getStyleClass().add("detail-body");
        ScrollPane sp = new ScrollPane(body);
        sp.setFitToWidth(true);
        sp.getStyleClass().add("page-scroll");
        return sp;
    }

    /**
     * Linha "Código 2FA" do painel de detalhes: o código atual (em dois
     * grupos, "123 456") e quantos segundos faltam para trocar, atualizados a
     * cada segundo. Copiar não pede a senha mestre — o código vale só alguns
     * segundos —, mas sai da área de transferência no prazo, como a senha.
     */
    private Region totpRow(PasswordEntry e) {
        Totp.Config cfg;
        try {
            cfg = Totp.parse(e.getTotp());
        } catch (Totp.InvalidTotpException ex) {
            return detailRow(app.text("totp.code"), detailValue(app.text("totp.invalid.stored"), true));
        }
        Label code = new Label();
        code.getStyleClass().add("totp-code");
        Label left = new Label();
        left.getStyleClass().add("totp-left");
        ProgressBar bar = new ProgressBar(1);
        bar.getStyleClass().add("totp-bar");
        bar.setPrefWidth(46);
        bar.setMaxHeight(6);
        String[] current = new String[1];
        Runnable update = () -> {
            long now = System.currentTimeMillis();
            current[0] = cfg.codeAt(now);
            code.setText(Totp.grouped(current[0]));
            int secs = cfg.secondsLeft(now);
            left.setText(app.text("totp.seconds", secs));
            bar.setProgress(secs / (double) cfg.period());
            left.getStyleClass().remove("totp-left-ending");
            if (secs <= 5) {
                left.getStyleClass().add("totp-left-ending");
            }
        };
        update.run();
        totpTicker = new Timeline(new KeyFrame(Duration.seconds(1), ev -> update.run()));
        totpTicker.setCycleCount(Animation.INDEFINITE);
        totpTicker.play();
        HBox value = new HBox(10, code, bar, left);
        value.setAlignment(Pos.CENTER_LEFT);
        value.setMinWidth(0);
        Button copy = iconButton(AppIcons.COPY, app.text("totp.copy"),
                () -> app.copyText(cfg.codeAt(System.currentTimeMillis()), app.text("totp.copied"), true));
        return detailRow(app.text("totp.code"), value, copy);
    }

    /** "Apagar histórico": confirma e regrava a credencial sem as senhas anteriores. */
    private void clearHistory(PasswordEntry e) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.setTitle(app.text("detail.history.clear.title"));
        alert.setHeaderText(app.text("detail.history.clear.header", e.getService()));
        Dialogs.setWrappingContent(alert, app.text("detail.history.clear.content"));
        app.styleDialog(alert);
        ButtonType clearType = new ButtonType(app.text("detail.history.clear"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(clearType, cancelType);
        Dialogs.enterCancels(alert.getDialogPane(), clearType, cancelType); // apagar não tem volta
        if (alert.showAndWait().orElse(cancelType) != clearType) {
            return;
        }
        PasswordEntry cleaned = e.withoutHistory();
        if (!app.replaceEntry(e, cleaned)) {
            return; // erro já mostrado (ou a credencial sumiu); nada mudou na tela
        }
        historyOpenFor = null;
        historyRevealedFor = null;
        app.showDetail(cleaned);
        app.status(app.text("detail.history.cleared"), true);
    }

    /**
     * "Criada em … · Alterada em …" (formato v3). Credenciais de antes do v3
     * não têm essas datas — o app não inventa: diz que são desconhecidas.
     */
    private Label datesLine(PasswordEntry e) {
        String text;
        if (e.getCreatedAt() <= 0 && e.getUpdatedAt() <= 0) {
            text = app.text("detail.dates.unknown");
        } else if (e.getCreatedAt() <= 0) {
            text = app.text("detail.dates.updated.only", app.dateTime(e.getUpdatedAt()));
        } else if (e.getUpdatedAt() <= e.getCreatedAt()) {
            text = app.text("detail.dates.created", app.dateTime(e.getCreatedAt()));
        } else {
            text = app.text("detail.dates.both", app.dateTime(e.getCreatedAt()), app.dateTime(e.getUpdatedAt()));
        }
        Label l = new Label(text);
        l.setWrapText(true);
        l.getStyleClass().add("detail-dates");
        return l;
    }

    private static void addLeakLine(VBox texts, String text) {
        Label l = new Label(text);
        l.setWrapText(true);
        l.getStyleClass().add("leak-detail");
        texts.getChildren().add(l);
    }
}
