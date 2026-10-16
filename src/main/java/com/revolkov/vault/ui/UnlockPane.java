package com.revolkov.vault.ui;

import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.function.Function;

/** View of the unlock dialog; authentication and recovery remain in MainApp. */
public final class UnlockPane extends VBox {
    private final Function<String, String> text;
    private final PasswordField masked = new PasswordField();
    private final TextField revealed = new TextField();
    private final Button eye = new Button();
    private final Button submit;
    private final Button hello;
    private final Hyperlink recovery;
    private final Hyperlink help;
    private final Label feedback = new Label();
    private final Label fieldLabel;
    private boolean passwordVisible;
    private boolean busy;
    private boolean throttled;

    public UnlockPane(Function<String, String> text) {
        this.text = text;
        getStyleClass().add("unlock-content");
        setAlignment(Pos.TOP_CENTER);
        setSpacing(0);

        ImageView logo = new ImageView(new Image(
                UnlockPane.class.getResource("/icons/icon-128.png").toExternalForm()));
        logo.setFitWidth(56);
        logo.setFitHeight(56);
        logo.setPreserveRatio(true);
        logo.setMouseTransparent(true);
        logo.getStyleClass().add("unlock-brand");
        Label title = new Label(text.apply("unlock.title"));
        title.getStyleClass().add("unlock-title");
        Label subtitle = new Label(text.apply("unlock.subtitle"));
        subtitle.setWrapText(true);
        subtitle.setAlignment(Pos.CENTER);
        subtitle.setMaxWidth(Double.MAX_VALUE);
        subtitle.getStyleClass().add("unlock-subtitle");
        VBox heading = new VBox(10, logo, title, subtitle);
        heading.setAlignment(Pos.CENTER);

        masked.setId("unlock-password-masked");
        revealed.setId("unlock-password-revealed");
        for (TextInputControl field : new TextInputControl[]{masked, revealed}) {
            field.setPromptText(text.apply("unlock.password.prompt"));
            field.setAccessibleText(text.apply("unlock.password.label"));
            field.getStyleClass().add("unlock-password-input");
            field.setMaxWidth(Double.MAX_VALUE);
        }
        revealed.textProperty().bindBidirectional(masked.textProperty());
        revealed.setVisible(false);
        revealed.setManaged(false);
        StackPane input = new StackPane(masked, revealed);
        HBox.setHgrow(input, Priority.ALWAYS);
        input.setMinWidth(0);
        eye.setId("unlock-eye");
        eye.getStyleClass().add("unlock-eye");
        updateEye();
        eye.setOnAction(e -> togglePassword());
        HBox row = new HBox(input, eye);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("unlock-password-row");
        PseudoClass focused = PseudoClass.getPseudoClass("focused");
        Runnable updateFocus = () -> row.pseudoClassStateChanged(focused,
                masked.isFocused() || revealed.isFocused());
        masked.focusedProperty().addListener((o, a, b) -> updateFocus.run());
        revealed.focusedProperty().addListener((o, a, b) -> updateFocus.run());
        fieldLabel = new Label(text.apply("unlock.password.label"));
        fieldLabel.getStyleClass().add("unlock-field-label");
        fieldLabel.setLabelFor(masked);
        VBox password = new VBox(8, fieldLabel, row);

        feedback.setId("unlock-feedback");
        feedback.setWrapText(true);
        feedback.setMaxWidth(Double.MAX_VALUE);
        feedback.getStyleClass().addAll("error-label", "unlock-feedback");

        submit = new Button(text.apply("unlock.action"));
        submit.setId("unlock-submit");
        submit.getStyleClass().addAll("button-primary", "unlock-submit");
        submit.setMaxWidth(Double.MAX_VALUE);
        submit.setDefaultButton(true);
        masked.setOnAction(e -> submit.fire());
        revealed.setOnAction(e -> submit.fire());
        recovery = new Hyperlink(text.apply("unlock.recovery"));
        recovery.setId("unlock-recovery");
        recovery.getStyleClass().add("unlock-recovery-link");
        help = new Hyperlink(text.apply("unlock.help"));
        help.setId("unlock-help");
        help.getStyleClass().add("unlock-help-link");
        VBox links = new VBox(4, recovery, help);
        links.setAlignment(Pos.CENTER);
        // Windows Hello: só aparece quando está ligado e disponível (ver showHello).
        hello = new Button(text.apply("unlock.hello"));
        hello.setId("unlock-hello");
        hello.getStyleClass().addAll("button-secondary", "unlock-hello");
        hello.setMaxWidth(Double.MAX_VALUE);
        hello.setVisible(false);
        hello.setManaged(false);
        VBox actions = new VBox(16, new VBox(10, submit, hello), links);
        VBox form = new VBox(0, password, feedback, actions);
        form.setMaxWidth(Double.MAX_VALUE);
        getChildren().addAll(heading, form);
        VBox.setMargin(form, new javafx.geometry.Insets(26, 0, 0, 0));
    }

    private TextInputControl activeField() {
        return passwordVisible ? revealed : masked;
    }

    private void togglePassword() {
        TextInputControl previous = activeField();
        int anchor = previous.getAnchor();
        int caret = previous.getCaretPosition();
        passwordVisible = !passwordVisible;
        masked.setVisible(!passwordVisible);
        masked.setManaged(!passwordVisible);
        revealed.setVisible(passwordVisible);
        revealed.setManaged(passwordVisible);
        fieldLabel.setLabelFor(activeField());
        updateEye();
        activeField().requestFocus();
        activeField().selectRange(anchor, caret);
    }

    private void updateEye() {
        String label = text.apply(passwordVisible ? "hide" : "reveal");
        eye.setGraphic(AppIcons.icon(passwordVisible ? AppIcons.EYE_OFF : AppIcons.EYE, 20));
        eye.setTooltip(new Tooltip(label));
        eye.setAccessibleText(label);
    }

    public char[] password() {
        return masked.getText().toCharArray();
    }

    public void clearPassword() {
        masked.clear();
        if (passwordVisible) {
            togglePassword();
        }
    }

    public void setFeedback(String message) {
        feedback.setText(message == null ? "" : message);
    }

    public void setBusy(boolean busy) {
        this.busy = busy;
        updateControls();
    }

    public boolean isBusy() {
        return busy;
    }

    public void setThrottled(boolean throttled) {
        this.throttled = throttled;
        updateControls();
    }

    private void updateControls() {
        boolean disabled = busy || throttled;
        masked.setDisable(disabled);
        revealed.setDisable(disabled);
        eye.setDisable(disabled);
        submit.setDisable(disabled);
        submit.setText(text.apply(busy ? "unlock.busy" : "unlock.action"));
        hello.setDisable(busy);
        recovery.setDisable(busy);
        help.setDisable(busy);
    }

    public void focusPassword() {
        Platform.runLater(() -> activeField().requestFocus());
    }

    /** Mostra (ou esconde) o botão "Desbloquear com Windows Hello". */
    public void showHello(boolean show) {
        hello.setVisible(show);
        hello.setManaged(show);
    }

    public Button submitButton() { return submit; }
    public Button helloButton() { return hello; }
    public Hyperlink recoveryLink() { return recovery; }
    public Hyperlink helpLink() { return help; }
}
