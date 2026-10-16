package com.revolkov.vault;

import com.revolkov.vault.model.CustomField;
import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.service.BackupPolicy;
import com.revolkov.vault.service.PasswordGenerator;
import com.revolkov.vault.service.PasswordStrengthEvaluator;
import com.revolkov.vault.service.Totp;
import com.revolkov.vault.service.UserPreferences;
import com.revolkov.vault.ui.AppIcons;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Painel direito de "Meu cofre" no modo NOVA CREDENCIAL / EDIÇÃO (e nota
 * segura): os campos, o gerador de senha, a força estimada, o 2FA, os
 * campos personalizados — e salvar.
 *
 * Os controles são criados uma vez (initFormFields, sob demanda) e
 * reaproveitados; build() os encaixa num layout novo a cada desenho. O
 * formulário guarda se está aberto e qual credencial está editando; quem
 * decide QUANDO abrir ou fechar é o MainApp (navegação, troca de seleção,
 * bloqueio), pelos métodos startNew / startEdit / startCopyOf / discard.
 */
final class CredentialForm {

    private final AppContext app;
    private final PasswordGenerator generator = new PasswordGenerator();

    // Enquanto true, o painel direito mostra o FORMULÁRIO (nova credencial se
    // editingEntry == null, edição se não). Ver MainApp.renderDetail().
    private boolean formOpen;
    // Quando não é nulo, o formulário está EDITANDO essa credencial (em vez
    // de criar uma nova). Ver startEdit() e save().
    private PasswordEntry editingEntry;

    private TextField serviceField;
    private TextField accountField;
    private TextField passwordField;   // guarda a senha em TEXTO PURO (é a "fonte da verdade")
    private PasswordField passwordMask; // versão visual mascarada (••••), espelha o campo acima
    private Button togglePasswordBtn;   // botão do "olho" que alterna entre os dois campos acima
    private TextField urlField;         // formato v2: URL do site (opcional)
    private TextArea notesField;        // formato v2: notas livres (opcional, multi-linha)
    private TextField tagsField;        // etiquetas, separadas por vírgula
    // Campos personalizados no formulário: uma linha por campo (ver addFieldRow).
    private VBox customFieldsBox;
    private final List<FieldRow> fieldRows = new ArrayList<>();
    // Formulário no modo NOTA SEGURA (só título, texto, etiquetas, campos).
    private boolean formIsNote;
    // 2FA no formulário: o link otpauth:// que será salvo ("" = sem código).
    private String formTotp = "";
    private Label formTotpStatus;
    private Button formTotpAdd;
    private Button formTotpRemove;
    private CheckBox favoriteCheck;
    private ProgressBar strengthBar;
    private Label strengthLabel;
    private boolean passwordVisible;
    private CheckBox upperCheck;
    private CheckBox lowerCheck;
    private CheckBox numberCheck;
    private CheckBox symbolCheck;
    private Spinner<Integer> lengthSpinner;
    // Opções do gerador que não fazem parte da credencial (o formato do cofre
    // não muda): ficam em UserPreferences, valendo para todas.
    private CheckBox excludeAmbiguousCheck;
    private CheckBox passphraseCheck;
    private Spinner<Integer> wordsSpinner;
    /** Mostra/esconde tamanho x palavras no formulário montado por último (os controles são reaproveitados). */
    private Runnable generatorModeApplier = () -> { };

    CredentialForm(AppContext app) {
        this.app = app;
    }

    boolean isOpen() {
        return formOpen;
    }

    /** A credencial em edição (null = credencial nova). */
    PasswordEntry editing() {
        return editingEntry;
    }

    /** Some da tela (outra página), sem esquecer o que estava em edição. */
    void hide() {
        formOpen = false;
    }

    /** Fecha sem limpar os campos (quem chama já vai desenhar outra coisa). */
    void markClosed() {
        formOpen = false;
        editingEntry = null;
    }

    /** Fecha o formulário sem salvar (limpa campos e sai do modo edição). */
    void discard() {
        formOpen = false;
        editingEntry = null;
        clear();
    }

    /** Formulário vazio de credencial nova. */
    void startNew() {
        editingEntry = null;
        clear();
        formOpen = true;
    }

    /** "Duplicar": formulário NOVO com os dados de {@code e} (menos o 2FA). */
    void startCopyOf(PasswordEntry e) {
        if (serviceField == null) {
            initFormFields(); // o formulário é criado sob demanda (ver startEdit)
        }
        editingEntry = null;
        clear();
        serviceField.setText(e.getService());
        accountField.setText(e.getAccount());
        urlField.setText(e.getUrl());
        notesField.setText(e.getNotes());
        tagsField.setText(String.join(", ", e.getTags()));
        favoriteCheck.setSelected(e.isFavorite());
        setFormFields(e.getFields());
        formIsNote = e.isNote();
        formTotp = ""; // o 2FA é da CONTA original; a cópia não leva
        refreshFormTotp();
        upperCheck.setSelected(e.isUseUpper());
        lowerCheck.setSelected(e.isUseLower());
        numberCheck.setSelected(e.isUseNumbers());
        symbolCheck.setSelected(e.isUseSymbols());
        lengthSpinner.getValueFactory().setValue(e.getLength());
        formOpen = true;
    }

    /**
     * "Editar": copia os dados da credencial para o formulário, deixando o
     * campo de senha em branco (a senha real só aparece se o usuário clicar
     * em "Ver senha" antes, ou digitar uma nova).
     */
    void startEdit(PasswordEntry selected) {
        if (serviceField == null) {
            initFormFields();
        }
        editingEntry = selected; // marca "modo edição" — ver save()
        serviceField.setText(selected.getService());
        accountField.setText(selected.getAccount());
        urlField.setText(selected.getUrl());
        notesField.setText(selected.getNotes());
        tagsField.setText(String.join(", ", selected.getTags()));
        favoriteCheck.setSelected(selected.isFavorite());
        setFormFields(selected.getFields());
        formIsNote = selected.isNote();
        formTotp = selected.getTotp();
        refreshFormTotp();
        passwordField.clear();
        passwordField.setPromptText(app.text("prompt.password.edit"));
        setPasswordVisible(false);
        upperCheck.setSelected(selected.isUseUpper());
        lowerCheck.setSelected(selected.isUseLower());
        numberCheck.setSelected(selected.isUseNumbers());
        symbolCheck.setSelected(selected.isUseSymbols());
        lengthSpinner.getValueFactory().setValue(selected.getLength());
        formOpen = true;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /** Texto do formulário sobre o 2FA desta credencial ("Nenhum" / "Configurado: Emissor"). */
    private void refreshFormTotp() {
        if (formTotpStatus == null) {
            return;
        }
        if (formTotp.isEmpty()) {
            formTotpStatus.setText(app.text("totp.form.none"));
            formTotpAdd.setText(app.text("totp.form.add"));
        } else {
            String who;
            try {
                Totp.Config c = Totp.parse(formTotp);
                who = !c.issuer().isEmpty() ? c.issuer() : c.label();
            } catch (Totp.InvalidTotpException ex) {
                who = "";
            }
            formTotpStatus.setText(who.isEmpty() ? app.text("totp.form.set") : app.text("totp.form.set.named", who));
            formTotpAdd.setText(app.text("totp.form.replace"));
        }
        formTotpRemove.setVisible(!formTotp.isEmpty());
        formTotpRemove.setManaged(!formTotp.isEmpty());
    }

    /**
     * Diálogo "Adicionar código 2FA": cola-se a chave secreta ou o link
     * otpauth:// que o site mostra. Enquanto digita, mostra o código que essa
     * chave gera AGORA, para conferir com o site antes de salvar. Na primeira
     * vez, avisa que guardar senha e 2FA juntos enfraquece o segundo fator.
     */
    private void onAddTotp() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(app.text("totp.add.title"));
        dialog.setHeaderText(app.text("totp.add.header"));
        app.styleDialog(dialog);
        TextField input = new TextField();
        input.setPromptText(app.text("totp.add.prompt"));
        Label help = new Label(app.text("totp.add.help"));
        help.setWrapText(true);
        help.getStyleClass().add("field-help");
        Label preview = new Label(" ");
        preview.setWrapText(true);
        preview.getStyleClass().add("totp-preview");
        VBox content = new VBox(10, input, preview, help, Widgets.screenReaderLabel(app.text("totp.add.field"), input));
        content.setPrefWidth(460);
        dialog.getDialogPane().setContent(content);
        ButtonType use = new ButtonType(app.text("totp.add.use"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().setAll(use, cancel);
        Node useBtn = dialog.getDialogPane().lookupButton(use);
        useBtn.setDisable(true);
        Totp.Config[] parsed = new Totp.Config[1];
        input.textProperty().addListener((o, a, t) -> {
            try {
                parsed[0] = Totp.parse(t);
                preview.setText(app.text("totp.add.preview", Totp.grouped(parsed[0].codeAt(System.currentTimeMillis()))));
                preview.getStyleClass().remove("totp-preview-error");
                useBtn.setDisable(false);
            } catch (Totp.InvalidTotpException ex) {
                parsed[0] = null;
                preview.setText(t == null || t.isBlank() ? " "
                        : app.text("totp.error." + ex.reason().name().toLowerCase(Locale.ROOT)));
                if (!preview.getStyleClass().contains("totp-preview-error")) {
                    preview.getStyleClass().add("totp-preview-error");
                }
                useBtn.setDisable(true);
            }
        });
        Platform.runLater(input::requestFocus);
        if (dialog.showAndWait().orElse(cancel) != use || parsed[0] == null) {
            return;
        }
        if (!UserPreferences.loadTotpWarned()) {
            Alert warn = new Alert(Alert.AlertType.WARNING);
            warn.setTitle(app.text("totp.warn.title"));
            warn.setHeaderText(app.text("totp.warn.header"));
            Dialogs.setWrappingContent(warn, app.text("totp.warn.content"));
            app.styleDialog(warn);
            ButtonType ok = new ButtonType(app.text("totp.warn.ok"), ButtonBar.ButtonData.OK_DONE);
            ButtonType back = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
            warn.getButtonTypes().setAll(back, ok);
            if (warn.showAndWait().orElse(back) != ok) {
                return;
            }
            UserPreferences.saveTotpWarned();
        }
        formTotp = parsed[0].toUri();
        refreshFormTotp();
    }

    /** Uma linha do formulário de campos: nome, valor (mascarado se oculto), "Oculto", remover. */
    private static final class FieldRow {
        final TextField name = new TextField();
        final TextField plain = new TextField();
        final PasswordField mask = new PasswordField();
        final CheckBox hidden = new CheckBox();
        final StackPane valueHolder = new StackPane();
        HBox node;
        // Valor oculto que veio do cofre: desmarcar "Oculto" pede a senha mestre.
        boolean protectedValue;
        boolean reverting;
    }

    private FieldRow addFieldRow(CustomField f, boolean fromVault) {
        FieldRow row = new FieldRow();
        row.name.setPromptText(app.text("fields.name.prompt"));
        row.name.setText(f.name());
        row.name.setPrefColumnCount(10);
        row.plain.setPromptText(app.text("fields.value.prompt"));
        row.mask.setPromptText(app.text("fields.value.prompt"));
        row.plain.textProperty().bindBidirectional(row.mask.textProperty());
        row.plain.setText(f.value());
        row.valueHolder.getChildren().addAll(row.plain, row.mask);
        HBox.setHgrow(row.valueHolder, Priority.ALWAYS);
        row.hidden.setText(app.text("fields.hidden"));
        row.hidden.setSelected(f.hidden());
        row.protectedValue = fromVault && f.hidden() && !f.value().isEmpty();
        Runnable showValue = () -> {
            row.plain.setVisible(!row.hidden.isSelected());
            row.mask.setVisible(row.hidden.isSelected());
        };
        showValue.run();
        row.hidden.selectedProperty().addListener((o, was, is) -> {
            if (row.reverting) {
                return;
            }
            if (!is && row.protectedValue) {
                if (!app.confirmMasterPassword(app.text("confirm.header.field.show"))) {
                    row.reverting = true;
                    row.hidden.setSelected(true);
                    row.reverting = false;
                    return;
                }
                row.protectedValue = false;
            }
            showValue.run();
        });
        Button remove = Widgets.iconButton(AppIcons.CLOSE, app.text("fields.remove"), () -> {
            customFieldsBox.getChildren().remove(row.node);
            fieldRows.remove(row);
        });
        row.node = new HBox(8, row.name, row.valueHolder, row.hidden, remove,
                Widgets.screenReaderLabel(app.text("fields.name.field"), row.name),
                Widgets.screenReaderLabel(app.text("fields.value.field"), row.plain),
                Widgets.screenReaderLabel(app.text("fields.value.field"), row.mask));
        row.node.setAlignment(Pos.CENTER_LEFT);
        row.node.getStyleClass().add("custom-field-row");
        fieldRows.add(row);
        customFieldsBox.getChildren().add(row.node);
        return row;
    }

    private void setFormFields(List<CustomField> fields) {
        if (customFieldsBox == null) {
            return;
        }
        fieldRows.clear();
        customFieldsBox.getChildren().clear();
        for (CustomField f : fields) {
            addFieldRow(f, true);
        }
    }

    /** O que está no formulário, já normalizado (linhas vazias somem). */
    private List<CustomField> formFields() {
        List<CustomField> raw = new ArrayList<>();
        for (FieldRow r : fieldRows) {
            raw.add(new CustomField(r.name.getText(), r.plain.getText(), r.hidden.isSelected()));
        }
        return PasswordEntry.normalizeFields(raw);
    }

    /** A senha nova é uma que esta credencial já usou: avisa e deixa voltar. */
    private boolean confirmReusePrevious(String service) {
        Alert alert = new Alert(Alert.AlertType.WARNING);
        alert.setTitle(app.text("history.reuse.title"));
        alert.setHeaderText(app.text("history.reuse.header", service));
        Dialogs.setWrappingContent(alert, app.text("history.reuse.content"));
        app.styleDialog(alert);
        ButtonType useType = new ButtonType(app.text("history.reuse.use"), ButtonBar.ButtonData.OTHER);
        ButtonType backType = new ButtonType(app.text("history.reuse.back"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(backType, useType);
        return alert.showAndWait().orElse(backType) == useType;
    }

    /** true se algum campo do formulário de credencial tem conteúdo digitado. */
    private boolean formHasContent() {
        if (serviceField == null) {
            return false;
        }
        return !isBlank(serviceField.getText())
                || !isBlank(accountField.getText())
                || !isBlank(passwordField.getText())
                || !isBlank(urlField.getText())
                || !isBlank(notesField.getText())
                || !isBlank(tagsField.getText())
                || favoriteCheck.isSelected()
                || !formFields().isEmpty()
                || !formTotp.isEmpty();
    }

    private static boolean textEquals(String a, String b) {
        return (a == null ? "" : a.strip()).equals(b == null ? "" : b.strip());
    }

    /**
     * Há diferença entre o que está no formulário e a credencial de origem?
     * Numa credencial NOVA, "sujo" é ter qualquer campo preenchido. Numa
     * EDIÇÃO, é qualquer campo diferente do original — senha em branco conta
     * como "manter a atual", ou seja, não é alteração.
     */
    boolean isDirty() {
        if (serviceField == null || !formOpen) {
            return false;
        }
        if (editingEntry == null) {
            return formHasContent();
        }
        PasswordEntry e = editingEntry;
        if (!textEquals(serviceField.getText(), e.getService())) {
            return true;
        }
        if (!textEquals(accountField.getText(), e.getAccount())) {
            return true;
        }
        if (!textEquals(urlField.getText(), e.getUrl())) {
            return true;
        }
        if (!textEquals(notesField.getText(), e.getNotes())) {
            return true;
        }
        if (!PasswordEntry.parseTagInput(tagsField.getText()).equals(e.getTags())
                || favoriteCheck.isSelected() != e.isFavorite()
                || !formFields().equals(e.getFields())
                || !formTotp.equals(e.getTotp())) {
            return true;
        }
        if (!isBlank(passwordField.getText())) {
            return true;
        }
        if (upperCheck.isSelected() != e.isUseUpper()
                || lowerCheck.isSelected() != e.isUseLower()
                || numberCheck.isSelected() != e.isUseNumbers()
                || symbolCheck.isSelected() != e.isUseSymbols()) {
            return true;
        }
        int curLen;
        try {
            curLen = Integer.parseInt(lengthSpinner.getEditor().getText().trim());
        } catch (RuntimeException ex) {
            curLen = e.getLength();
        }
        return curLen != e.getLength();
    }

    /** Painel direito no modo NOVA CREDENCIAL / EDIÇÃO. */
    Region build() {
        if (serviceField == null) {
            initFormFields();
        }
        boolean editing = editingEntry != null;

        Label heading = new Label(formIsNote
                ? app.text(editing ? "note.form.edit.title" : "note.form.new.title")
                : app.text(editing ? "form.edit.title" : "form.new.title"));
        heading.getStyleClass().add("detail-title");
        notesField.setPrefRowCount(formIsNote ? 10 : 2);
        serviceField.setPromptText(app.text(formIsNote ? "note.title.prompt" : "prompt.service"));
        notesField.setPromptText(app.text(formIsNote ? "note.text.prompt" : "prompt.notes"));
        // Tipo (só ao criar): credencial ou nota segura. O que já foi digitado
        // nos campos em comum (nome, texto, etiquetas, campos) continua lá.
        HBox typeBar = null;
        if (!editing) {
            ToggleGroup typeGroup = new ToggleGroup();
            ToggleButton asLogin = new ToggleButton(app.text("type.login"));
            ToggleButton asNote = new ToggleButton(app.text("type.note"));
            for (ToggleButton tb : List.of(asLogin, asNote)) {
                tb.setToggleGroup(typeGroup);
                tb.getStyleClass().add("type-toggle");
            }
            asLogin.getStyleClass().add("type-toggle-left");
            asNote.getStyleClass().add("type-toggle-right");
            (formIsNote ? asNote : asLogin).setSelected(true);
            typeGroup.selectedToggleProperty().addListener((o, was, now) -> {
                if (now == null) {
                    was.setSelected(true); // sempre um dos dois marcado
                    return;
                }
                boolean note = now == asNote;
                if (note != formIsNote) {
                    formIsNote = note;
                    app.showDetail(null);
                }
            });
            typeBar = new HBox(0, asLogin, asNote);
            typeBar.getStyleClass().add("type-bar");
        }

        GridPane grid = new GridPane();
        grid.setHgap(14);
        grid.setVgap(0);
        // Duas colunas de largura igual: "Serviço" e "Conta" dividem a mesma
        // linha (economiza uma linha inteira de altura, o que evita a barra de
        // rolagem na janela de 1280x720); o resto atravessa as duas.
        for (int i = 0; i < 2; i++) {
            ColumnConstraints fc = new ColumnConstraints();
            fc.setPercentWidth(50);
            fc.setHgrow(Priority.ALWAYS);
            grid.getColumnConstraints().add(fc);
        }
        int r = 0;
        if (formIsNote) {
            grid.add(app.fieldBlock(app.text("note.title"), serviceField), 0, r++, 2, 1);
            grid.add(app.fieldBlock(app.text("note.text"), notesField), 0, r++, 2, 1);
        } else {
        grid.add(app.fieldBlock(app.text("service"), serviceField), 0, r);
        grid.add(app.fieldBlock(app.text("account"), accountField), 1, r++);
        grid.add(app.fieldBlock(app.text("password"), passwordRowNode()), 0, r++, 2, 1);
        grid.add(strengthRowNode(), 0, r++, 2, 1);
        grid.add(generationControlsNode(), 0, r++, 2, 1);
        grid.add(app.fieldBlock(app.text("url"), urlField), 0, r++, 2, 1);
        if (UserPreferences.loadTotpEnabled()) {
            HBox totpBox = new HBox(10, formTotpStatus, formTotpAdd, formTotpRemove);
            totpBox.setAlignment(Pos.CENTER_LEFT);
            grid.add(app.fieldBlock(app.text("totp.code"), totpBox), 0, r++, 2, 1);
        }
        }
        grid.add(app.fieldBlock(app.text("tags"), tagsField), 0, r++, 2, 1);
        Button addField = new Button("+  " + app.text("fields.add"));
        addField.getStyleClass().add("button-ghost");
        addField.setOnAction(a -> addFieldRow(new CustomField("", "", false), false).name.requestFocus());
        addField.disableProperty().bind(javafx.beans.binding.Bindings.size(customFieldsBox.getChildren())
                .greaterThanOrEqualTo(PasswordEntry.MAX_FIELDS));
        Label fieldsHelp = new Label(app.text("fields.help"));
        fieldsHelp.setWrapText(true);
        fieldsHelp.getStyleClass().add("field-help");
        grid.add(app.fieldBlock(app.text("fields.title"), new VBox(6, customFieldsBox, addField, fieldsHelp)), 0, r++, 2, 1);
        if (!formIsNote) {
            grid.add(app.fieldBlock(app.text("notes"), notesField), 0, r++, 2, 1);
        }
        VBox favBlock = new VBox(favoriteCheck);
        favBlock.getStyleClass().add("field-block");
        grid.add(favBlock, 0, r++, 2, 1);

        Button save = new Button(app.text(formIsNote ? "note.save" : "form.save"));
        save.getStyleClass().add("button-primary");
        save.setOnAction(e -> save());
        Button cancel = new Button(app.text("form.cancel"));
        cancel.getStyleClass().add("button-ghost");
        cancel.setOnAction(e -> {
            formOpen = false;
            editingEntry = null;
            app.showDetail(app.selected());
            app.refreshLayout();
        });
        HBox buttons = new HBox(10, save, cancel);

        VBox body = new VBox(8, heading);
        if (typeBar != null) {
            body.getChildren().add(typeBar);
        }
        body.getChildren().addAll(grid, buttons);
        body.getStyleClass().add("detail-body");
        ScrollPane sp = new ScrollPane(body);
        sp.setFitToWidth(true);
        sp.getStyleClass().add("page-scroll");
        Platform.runLater(() -> serviceField.requestFocus());
        return sp;
    }

    /**
     * Cria (uma única vez) os controles do formulário de credencial. Eles são
     * reaproveitados a cada vez que o formulário é desenhado, então vivem como
     * campos da classe e não dentro de um layout.
     */
    private void initFormFields() {
        serviceField = new TextField();
        serviceField.setPromptText(app.text("prompt.service"));
        serviceField.setMaxWidth(Double.MAX_VALUE);
        serviceField.focusedProperty().addListener((obs, was, is) -> {
            if (!is && !formIsNote) {
                loadPreferencesForService(serviceField.getText());
            }
        });

        accountField = new TextField();
        accountField.setPromptText(app.text("prompt.account"));
        accountField.setMaxWidth(Double.MAX_VALUE);

        // Enter percorre Serviço -> Conta -> Senha; no campo de senha, salva.
        serviceField.setOnAction(e -> accountField.requestFocus());
        accountField.setOnAction(e -> (passwordVisible ? passwordField : passwordMask).requestFocus());

        passwordField = new TextField();
        passwordField.setPromptText(app.text("prompt.password"));
        passwordField.setMaxWidth(Double.MAX_VALUE);
        passwordField.setOnAction(e -> save());

        passwordMask = new PasswordField();
        passwordMask.setPromptText(app.text("prompt.password"));
        passwordMask.setMaxWidth(Double.MAX_VALUE);
        passwordMask.textProperty().bindBidirectional(passwordField.textProperty());
        passwordMask.setOnAction(e -> save());

        togglePasswordBtn = new Button();
        togglePasswordBtn.getStyleClass().add("button-eye");
        togglePasswordBtn.setOnAction(e -> togglePasswordVisibility());
        setPasswordVisible(false);

        strengthBar = new ProgressBar(0);
        strengthBar.setMaxWidth(Double.MAX_VALUE);
        strengthLabel = new Label();
        strengthLabel.setMinWidth(90);
        passwordField.textProperty().addListener((obs, o, n) -> updateStrengthIndicator(n));
        updateStrengthIndicator("");

        urlField = new TextField();
        urlField.setPromptText(app.text("prompt.url"));
        urlField.setMaxWidth(Double.MAX_VALUE);
        urlField.setOnAction(e -> save());

        tagsField = new TextField();
        tagsField.setPromptText(app.text("prompt.tags"));
        tagsField.setMaxWidth(Double.MAX_VALUE);
        tagsField.setOnAction(e -> save());
        favoriteCheck = new CheckBox(app.text("form.favorite"));
        customFieldsBox = new VBox(6);
        customFieldsBox.getStyleClass().add("custom-fields-box");
        formTotpStatus = new Label();
        formTotpStatus.getStyleClass().add("field-help");
        formTotpStatus.setMinWidth(0);
        HBox.setHgrow(formTotpStatus, Priority.ALWAYS);
        formTotpStatus.setMaxWidth(Double.MAX_VALUE);
        formTotpAdd = new Button();
        formTotpAdd.getStyleClass().add("button-secondary");
        formTotpAdd.setMinWidth(Region.USE_PREF_SIZE);
        formTotpAdd.setOnAction(a -> onAddTotp());
        formTotpRemove = new Button(app.text("totp.form.remove"));
        formTotpRemove.getStyleClass().add("button-ghost");
        formTotpRemove.setMinWidth(Region.USE_PREF_SIZE);
        formTotpRemove.setOnAction(a -> {
            formTotp = "";
            refreshFormTotp();
        });
        refreshFormTotp();

        notesField = new TextArea();
        notesField.setPromptText(app.text("prompt.notes"));
        // Tab sai do campo (como em qualquer outro) em vez de inserir uma
        // tabulação: sem isto, quem usa só o teclado ficava preso nas notas.
        notesField.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, ev -> {
            if (ev.getCode() == KeyCode.TAB && !ev.isControlDown()) {
                ev.consume();
                notesField.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED,
                        "", "", KeyCode.TAB, ev.isShiftDown(), true, false, false));
            }
        });
        notesField.setWrapText(true);
        notesField.setPrefRowCount(2);
        notesField.setMaxWidth(Double.MAX_VALUE);

        upperCheck = new CheckBox(app.text("uppercase"));
        lowerCheck = new CheckBox(app.text("lowercase"));
        numberCheck = new CheckBox(app.text("numbers"));
        symbolCheck = new CheckBox(app.text("symbols"));
        upperCheck.setSelected(true);
        lowerCheck.setSelected(true);
        numberCheck.setSelected(true);
        symbolCheck.setSelected(true);

        lengthSpinner = new Spinner<>(4, 64, 14);
        lengthSpinner.setEditable(true);
        lengthSpinner.setAccessibleText(app.text("generator.length.name"));

        excludeAmbiguousCheck = new CheckBox(app.text("generator.exclude.ambiguous"));
        excludeAmbiguousCheck.setTooltip(new Tooltip(app.text("generator.exclude.ambiguous.tip")));
        excludeAmbiguousCheck.setSelected(UserPreferences.loadGeneratorExcludeAmbiguous());
        excludeAmbiguousCheck.selectedProperty().addListener((o, a, v) -> UserPreferences.saveGeneratorExcludeAmbiguous(v));

        passphraseCheck = new CheckBox(app.text("generator.passphrase"));
        passphraseCheck.setTooltip(new Tooltip(app.text("generator.passphrase.tip")));
        passphraseCheck.setSelected(UserPreferences.loadGeneratorPassphrase());
        passphraseCheck.selectedProperty().addListener((o, a, v) -> {
            UserPreferences.saveGeneratorPassphrase(v);
            generatorModeApplier.run();
        });

        wordsSpinner = new Spinner<>(PasswordGenerator.MIN_WORDS, PasswordGenerator.MAX_WORDS,
                UserPreferences.loadGeneratorWords());
        wordsSpinner.setPrefWidth(70);
        wordsSpinner.valueProperty().addListener((o, a, v) -> {
            if (v != null) {
                UserPreferences.saveGeneratorWords(v);
            }
        });
    }

    /** Campo de senha (texto/máscara empilhados) + olho + "Gerar senha". */
    private Region passwordRowNode() {
        StackPane stack = new StackPane(passwordField, passwordMask);
        HBox.setHgrow(stack, Priority.ALWAYS);
        Button gen = new Button(app.text("generate"));
        gen.getStyleClass().add("button-outline");
        gen.setOnAction(e -> onGenerate());
        // Os dois campos (visível e mascarado) se anunciam como "Senha".
        return new HBox(6, stack, togglePasswordBtn, gen,
                Widgets.screenReaderLabel(app.text("password"), passwordField),
                Widgets.screenReaderLabel(app.text("password"), passwordMask));
    }

    /** Barra + rótulo "Força estimada". */
    private Region strengthRowNode() {
        Label caption = new Label(app.text("strength.label"));
        caption.getStyleClass().add("field-label");
        HBox.setHgrow(strengthBar, Priority.ALWAYS);
        HBox bar = new HBox(10, caption, strengthBar, strengthLabel);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("field-block");
        return bar;
    }

    /**
     * Opções de geração sempre visíveis (tipos de caractere + tamanho), mais
     * "sem ambíguos" e o modo frase-senha. No modo frase-senha, o tamanho dá
     * lugar ao número de palavras; Maiúsculas/Números continuam valendo
     * (palavras com inicial maiúscula / um algarismo no fim).
     */
    private Region generationControlsNode() {
        HBox lengthBox = new HBox(8, new Label(app.text("length")), lengthSpinner,
                Widgets.screenReaderLabel(app.text("generator.length.name"), lengthSpinner.getEditor()));
        lengthBox.setAlignment(Pos.CENTER_LEFT);
        HBox wordsBox = new HBox(8, new Label(app.text("generator.words")), wordsSpinner,
                Widgets.screenReaderLabel(app.text("generator.words.name"), wordsSpinner.getEditor()));
        wordsBox.setAlignment(Pos.CENTER_LEFT);
        // FlowPane: tudo numa linha quando cabe, e quebra pra segunda linha só
        // se a janela ficar estreita — em vez de forçar largura mínima.
        FlowPane options = new FlowPane(16, 6, upperCheck, lowerCheck, numberCheck, symbolCheck, lengthBox);
        options.setAlignment(Pos.CENTER_LEFT);
        FlowPane extras = new FlowPane(16, 6, excludeAmbiguousCheck, passphraseCheck, wordsBox);
        extras.setAlignment(Pos.CENTER_LEFT);

        generatorModeApplier = () -> {
            boolean phrase = passphraseCheck.isSelected();
            lengthBox.setVisible(!phrase);
            lengthBox.setManaged(!phrase);
            wordsBox.setVisible(phrase);
            wordsBox.setManaged(phrase);
            lowerCheck.setDisable(phrase);
            symbolCheck.setDisable(phrase);
            excludeAmbiguousCheck.setDisable(phrase);
        };
        generatorModeApplier.run();
        return app.fieldBlock(app.text("options.generation"), new VBox(6, options, extras));
    }

    /**
     * Alterna entre mostrar a senha em texto puro (passwordField visível) ou
     * mascarada (passwordMask visível). Só um dos dois fica visível por vez.
     * "managed(false)" tira o nó do cálculo de layout também, não só da tela
     * — sem isso, o campo invisível ainda ocuparia espaço "fantasma".
     */
    private void setPasswordVisible(boolean visible) {
        passwordVisible = visible;
        passwordField.setVisible(visible);
        passwordField.setManaged(visible);
        passwordMask.setVisible(!visible);
        passwordMask.setManaged(!visible);
        if (togglePasswordBtn != null) {
            togglePasswordBtn.setGraphic(AppIcons.icon(visible ? AppIcons.EYE_OFF : AppIcons.EYE, 18, "app-icon-eye"));
            togglePasswordBtn.setTooltip(new Tooltip(app.text(visible ? "hide" : "reveal")));
            togglePasswordBtn.setAccessibleText(app.text(visible ? "hide" : "reveal"));
        }
    }

    private void togglePasswordVisibility() {
        setPasswordVisible(!passwordVisible);
    }

    /**
     * Pede pro avaliador de força calcular o resultado e atualiza a barra
     * (cor + preenchimento) e o texto ("Fraca", "Forte"...) na tela.
     */
    private void updateStrengthIndicator(String password) {
        PasswordStrengthEvaluator.Result result = app.strengthEvaluator().evaluate(password);
        strengthBar.setProgress(result.fraction());
        // -fx-accent controla a cor de preenchimento padrão de uma ProgressBar.
        strengthBar.setStyle("-fx-accent: " + result.color() + ";");
        strengthLabel.setText(strengthLevelText(app, result.level()));
        strengthLabel.setStyle("-fx-text-fill: " + result.color() + ";");
    }

    /** Rótulo traduzido de um nível do PasswordStrengthEvaluator ("" para campo vazio). */
    static String strengthLevelText(AppContext app, PasswordStrengthEvaluator.Level level) {
        return switch (level) {
            case NONE -> "";
            case VERY_WEAK -> app.text("strength.very_weak");
            case WEAK -> app.text("strength.weak");
            case FAIR -> app.text("strength.fair");
            case STRONG -> app.text("strength.strong");
            case VERY_STRONG -> app.text("strength.very_strong");
        };
    }

    /** Botão "Gerar senha": pede uma senha nova pro PasswordGenerator, seguindo as opções marcadas. */
    private int normalizedPasswordLength() {
        String text = lengthSpinner.getEditor().getText();
        int length = 14;
        try {
            if (text != null && !text.isBlank()) {
                length = Integer.parseInt(text.trim());
            }
        } catch (NumberFormatException ignored) {
            // A value typed manually may be incomplete while the user is editing it.
        }
        length = Math.max(4, Math.min(64, length));
        lengthSpinner.getValueFactory().setValue(length);
        return length;
    }

    private void onGenerate() {
        try {
            String password = passphraseCheck.isSelected()
                    ? generator.generatePassphrase(wordsSpinner.getValue(),
                            upperCheck.isSelected(), numberCheck.isSelected())
                    : generator.generate(
                            normalizedPasswordLength(),
                            upperCheck.isSelected(),
                            lowerCheck.isSelected(),
                            numberCheck.isSelected(),
                            symbolCheck.isSelected(),
                            excludeAmbiguousCheck.isSelected());
            passwordField.setText(password);
            setPasswordVisible(true); // mostra a senha recém-gerada, pro usuário conferir
            app.status(app.text("status.generated"), true);
        } catch (IllegalArgumentException ex) {
            // O PasswordGenerator lança essa exceção se nenhuma caixinha
            // estiver marcada (não dá pra gerar senha sem nenhum tipo de caractere).
            // A mensagem da exceção está fixa em português, então mostramos a
            // versão traduzida daqui em vez de ex.getMessage(). O outro motivo
            // possível (tamanho <= 0) não chega aqui: normalizedPasswordLength()
            // já limita o valor entre 4 e 64 antes de gerar.
            app.dialogs().error(app.text("error.no.charset"));
        }
    }

    /**
     * Botão "Salvar": cria (ou atualiza, se estiver editando) uma credencial
     * e grava tudo de novo no arquivo .txt.
     */
    boolean save() {
        if (formIsNote) {
            return saveNote();
        }
        String service = serviceField.getText();
        String account = accountField.getText();
        String typedPassword = passwordField.getText();

        if (service == null || service.isBlank() || account == null || account.isBlank()) {
            app.dialogs().error(app.text("error.fill.fields"));
            return false;
        }

        // Decide qual senha usar:
        // - Se está editando e o campo de senha ficou em branco, mantém a senha antiga.
        // - Se não está editando, o campo de senha é obrigatório.
        // - Caso contrário, usa o que foi digitado/gerado.
        String finalPassword;
        if (editingEntry != null && (typedPassword == null || typedPassword.isBlank())) {
            finalPassword = editingEntry.getPassword();
        } else if (typedPassword == null || typedPassword.isBlank()) {
            app.dialogs().error(app.text("error.need.password"));
            return false;
        } else {
            finalPassword = typedPassword;
        }

        String url = urlField.getText() == null ? "" : urlField.getText().strip();
        String notes = notesField.getText() == null ? "" : notesField.getText().strip();

        // PasswordEntry não tem "setters" (é um objeto praticamente imutável),
        // então pra "editar" uma credencial a gente na verdade cria um objeto
        // NOVO com os dados atualizados e substitui o antigo na lista.
        PasswordEntry draft = new PasswordEntry(
                service.trim(), account.trim(), finalPassword,
                url, notes,
                upperCheck.isSelected(), lowerCheck.isSelected(),
                numberCheck.isSelected(), symbolCheck.isSelected(),
                normalizedPasswordLength())
                .withTags(PasswordEntry.parseTagInput(tagsField.getText()))
                .withFavorite(favoriteCheck.isSelected())
                .withFields(formFields())
                // Recurso 2FA desligado: o formulário não mostra o campo, então
                // a edição mantém o código que já estava salvo (sem apagar nada).
                .withTotp(UserPreferences.loadTotpEnabled() ? formTotp
                        : editingEntry != null ? editingEntry.getTotp() : "");
        // Identidade (formato v3): edição mantém o identificador e a data de
        // criação da credencial editada; credencial nova ganha os seus agora.
        long now = System.currentTimeMillis();
        PasswordEntry newEntry = editingEntry != null ? draft.editedFrom(editingEntry, now) : draft.asNew(now);

        // Voltar para uma senha que esta credencial JÁ usou desfaz a troca —
        // se a antiga foi trocada por ter vazado, ela continua comprometida.
        if (editingEntry != null && !finalPassword.equals(editingEntry.getPassword())
                && editingEntry.usedBefore(finalPassword) && !confirmReusePrevious(editingEntry.getService())) {
            return false; // formulário continua aberto
        }

        PasswordEntry previousEntry = editingEntry; // null = credencial nova
        // As mudanças são montadas numa CÓPIA da lista; `app.entries()` (o que a
        // tela mostra) só muda depois que o cofre foi gravado com sucesso.
        List<PasswordEntry> replaced = new ArrayList<>();
        if (editingEntry != null) {
            // Estamos editando: substitui o objeto antigo específico da lista.
            replaced.add(editingEntry);
        } else {
            // Credencial nova com o mesmo serviço+conta de uma já existente
            // (digitada de novo, ou vinda de "Duplicar"): pergunta antes —
            // substituir em silêncio apagaria a senha antiga sem aviso.
            List<PasswordEntry> sameKey = app.entries().stream()
                    .filter(existing -> existing.getService().equalsIgnoreCase(service.trim())
                            && existing.getAccount().equalsIgnoreCase(account.trim()))
                    .toList();
            if (!sameKey.isEmpty()) {
                DuplicateChoice choice = askDuplicateOnSave(service.trim(), account.trim());
                if (choice == DuplicateChoice.CANCEL) {
                    return false; // formulário continua aberto, nada foi alterado
                }
                if (choice == DuplicateChoice.EDIT_EXISTING) {
                    // Passa a EDITAR a que já existe, mantendo o que foi
                    // digitado no formulário; nada é gravado até a pessoa
                    // revisar e clicar em Salvar (senha em branco = mantém a
                    // senha atual dela, como em toda edição).
                    PasswordEntry existing = sameKey.get(0);
                    editingEntry = existing;
                    passwordField.setPromptText(app.text("prompt.password.edit"));
                    app.showDetail(existing);
                    app.refreshLayout();
                    app.status(app.text("save.dup.editing", existing.getService()), false);
                    return false;
                }
                if (choice == DuplicateChoice.REPLACE) {
                    replaced.addAll(sameKey);
                    // Substituir = editar a existente: a senha que ela tinha
                    // vai para o histórico em vez de sumir.
                    newEntry = draft.editedFrom(sameKey.get(0), now);
                    if (!UserPreferences.loadTotpEnabled()) {
                        newEntry = newEntry.withTotp(sameKey.get(0).getTotp());
                    }
                    previousEntry = sameKey.get(0);
                }
            }
        }
        List<PasswordEntry> updated = new ArrayList<>(app.entries());
        updated.removeIf(x -> replaced.stream().anyMatch(r -> r == x));
        updated.add(newEntry);
        if (!app.persistActive(updated)) {
            return false; // erro já mostrado; lista e formulário ficam como estavam
        }
        // Gravou: agora sim aplica na lista da tela.
        app.applySaved(replaced, newEntry);

        // Lembrete de backup (ver checkBackupReminder): credencial nova ou
        // qualquer campo alterado = algo que o último backup não tem
        // (regra em BackupPolicy; salvar sem mudar nada não conta).
        if (BackupPolicy.savedCredentialNeedsBackup(previousEntry, newEntry)) {
            UserPreferences.markBackupPendingIfNeeded();
        }

        app.status(app.text("status.saved", service.trim()), true);
        editingEntry = null;
        formOpen = false;
        clear();
        app.showSaved(newEntry);

        // Aviso de senha duplicada: comparado DEPOIS de já ter salvo, porque
        // "sem bloquear nem nada" — a credencial já está garantida no cofre
        // antes de qualquer aviso aparecer na tela.
        PasswordEntry savedEntry = newEntry;
        List<String> outrosServicos = app.entries().stream()
                .filter(existing -> existing != savedEntry && existing.getPassword().equals(savedEntry.getPassword()))
                .map(PasswordEntry::getService)
                .distinct()
                .toList();
        if (!outrosServicos.isEmpty()) {
            app.warnDuplicatePassword(savedEntry.getService(), String.join(", ", outrosServicos));
        }
        return true;
    }

    /**
     * Salvar no modo nota segura: só o título é obrigatório. Sem conta nem
     * senha, não há pergunta de duplicado (serviço + conta) nem aviso de
     * senha repetida.
     */
    private boolean saveNote() {
        String title = serviceField.getText() == null ? "" : serviceField.getText().strip();
        if (title.isEmpty()) {
            app.dialogs().error(app.text("note.error.title"));
            return false;
        }
        String text = notesField.getText() == null ? "" : notesField.getText().strip();
        PasswordEntry draft = PasswordEntry.note(title, text)
                .withTags(PasswordEntry.parseTagInput(tagsField.getText()))
                .withFavorite(favoriteCheck.isSelected())
                .withFields(formFields());
        long now = System.currentTimeMillis();
        PasswordEntry previous = editingEntry;
        PasswordEntry saved = previous != null ? draft.editedFrom(previous, now) : draft.asNew(now);
        List<PasswordEntry> updated = new ArrayList<>(app.entries());
        updated.removeIf(x -> x == previous);
        updated.add(saved);
        if (!app.persistActive(updated)) {
            return false;
        }
        app.applySaved(previous == null ? List.of() : List.of(previous), saved);
        if (BackupPolicy.savedCredentialNeedsBackup(previous, saved)) {
            UserPreferences.markBackupPendingIfNeeded();
        }
        app.status(app.text("note.saved", saved.getService()), true);
        editingEntry = null;
        formOpen = false;
        clear();
        app.showSaved(saved);
        return true;
    }

    /**
     * Chamado quando o usuário sai do campo "Serviço". Se já existe uma
     * credencial salva pra esse mesmo serviço, copia as opções de geração
     * usadas da última vez (maiúsculas, símbolos, tamanho...), pra manter
     * consistência sem o usuário precisar lembrar/reconfigurar tudo de novo.
     */
    private void loadPreferencesForService(String service) {
        if (service == null || service.isBlank()) {
            return;
        }
        // Stream + filter + findFirst: percorre a lista procurando a primeira
        // credencial cujo serviço bate (ignorando maiúsculas/minúsculas).
        Optional<PasswordEntry> existing = app.entries().stream()
                .filter(entry -> entry.getService().equalsIgnoreCase(service.trim()))
                .findFirst();
        // ifPresent só executa o bloco se realmente encontrou alguma coisa.
        existing.ifPresent(entry -> {
            upperCheck.setSelected(entry.isUseUpper());
            lowerCheck.setSelected(entry.isUseLower());
            numberCheck.setSelected(entry.isUseNumbers());
            symbolCheck.setSelected(entry.isUseSymbols());
            lengthSpinner.getValueFactory().setValue(entry.getLength());
            app.status(app.text("status.prefs.loaded", entry.getService()), false);
        });
    }

    /** Zera os controles do formulário de credencial. Não mexe na seleção da lista. */
    void clear() {
        if (serviceField == null) {
            return;
        }
        serviceField.clear();
        accountField.clear();
        urlField.clear();
        notesField.clear();
        tagsField.clear();
        favoriteCheck.setSelected(false);
        setFormFields(List.of());
        formIsNote = false;
        formTotp = "";
        refreshFormTotp();
        passwordField.clear();
        passwordField.setPromptText(app.text("prompt.password"));
        setPasswordVisible(false);
        upperCheck.setSelected(true);
        lowerCheck.setSelected(true);
        numberCheck.setSelected(true);
        symbolCheck.setSelected(true);
        lengthSpinner.getValueFactory().setValue(14);
    }

    private enum DuplicateChoice { EDIT_EXISTING, REPLACE, KEEP_BOTH, CANCEL }

    /** Já existe serviço+conta igual: substituir, manter as duas ou cancelar? */
    private DuplicateChoice askDuplicateOnSave(String service, String account) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.setTitle(app.text("save.dup.title"));
        alert.setHeaderText(app.text("save.dup.header", service, account));
        Dialogs.setWrappingContent(alert, app.text("save.dup.content"));
        app.styleDialog(alert);
        ButtonType editType = new ButtonType(app.text("save.dup.edit"), ButtonBar.ButtonData.OK_DONE);
        ButtonType replaceType = new ButtonType(app.text("save.dup.replace"), ButtonBar.ButtonData.OTHER);
        ButtonType keepType = new ButtonType(app.text("save.dup.keep"), ButtonBar.ButtonData.OTHER);
        ButtonType cancelType = new ButtonType(app.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(editType, replaceType, keepType, cancelType);
        ButtonType answer = alert.showAndWait().orElse(cancelType);
        if (answer == editType) {
            return DuplicateChoice.EDIT_EXISTING;
        }
        if (answer == replaceType) {
            return DuplicateChoice.REPLACE;
        }
        return answer == keepType ? DuplicateChoice.KEEP_BOTH : DuplicateChoice.CANCEL;
    }
}
