package com.revolkov.vault;

import com.revolkov.vault.service.AppLog;
import com.revolkov.vault.service.RecoveryPhraseQuiz;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.print.PrinterJob;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Telas da frase de recuperação recém-gerada: mostrar as 10 palavras (com a
 * trava de 5 s + "eu guardei"), conferir palavras sorteadas e imprimir /
 * salvar em PDF. Usadas na criação do cofre, na primeira abertura de um
 * cofre antigo e quando a pessoa gera uma frase nova na página Segurança.
 */
final class RecoveryPhraseScreen {

    private final AppContext app;

    RecoveryPhraseScreen(AppContext app) {
        this.app = app;
    }

    /**
     * Tela mostrada toda vez que uma frase de recuperação NOVA é gerada —
     * cofre recém-criado ou geração manual pela página Segurança. Mostra as
     * 10 palavras, oferece imprimir, e só libera "Continuar" depois de 5
     * segundos E da caixinha "eu guardei isso" marcada. As duas condições
     * juntas importam: só o tempo passando é fraco (a maioria espera sem
     * prestar atenção e clica assim que libera) — a caixinha força um gesto
     * deliberado, não só esperar.
     *
     * Depois de "Continuar", pede {@value RecoveryPhraseQuiz#QUESTIONS}
     * palavras de posições sorteadas (askRecoveryWords): marcar a caixinha
     * sem ter guardado é fácil; acertar palavras sorteadas, não. Errou ou
     * quer conferir? "Ver a frase de novo" volta para esta tela.
     *
     * Devolve true se a pessoa concluiu (frase + palavras conferidas); false
     * se fechou a tela da frase (X) sem concluir.
     */
    boolean showRecoveryPhraseScreen(List<String> words) {
        while (true) {
            if (!showRecoveryPhraseOnce(words)) {
                return false;
            }
            if (askRecoveryWords(words)) {
                return true;
            }
        }
    }

    /**
     * Pede as palavras de {@value RecoveryPhraseQuiz#QUESTIONS} posições
     * sorteadas da frase. true = conferiu; false = a pessoa pediu para ver a
     * frase de novo (botão ou X).
     */
    private boolean askRecoveryWords(List<String> words) {
        List<Integer> positions = RecoveryPhraseQuiz.pickPositions(
                words.size(), RecoveryPhraseQuiz.QUESTIONS, new java.security.SecureRandom());

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(MainApp.APP_NAME + " - " + app.text("recovery.create.title"));
        dialog.setHeaderText(app.text("recovery.quiz.header"));
        app.styleDialog(dialog);

        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(8);
        List<TextField> fields = new ArrayList<>();
        for (int i = 0; i < positions.size(); i++) {
            Label label = new Label(app.text("recovery.quiz.word", positions.get(i) + 1));
            TextField field = new TextField();
            label.setLabelFor(field); // "Palavra nº 3" é o nome do campo para o leitor de tela
            fields.add(field);
            grid.add(label, 0, i);
            grid.add(field, 1, i);
        }
        Label error = new Label();
        error.getStyleClass().add("error-label");
        error.setWrapText(true);
        error.setMaxWidth(380);
        dialog.getDialogPane().setContent(new VBox(10, grid, error));

        ButtonType confirmType = new ButtonType(app.text("recovery.quiz.confirm"), ButtonBar.ButtonData.OK_DONE);
        ButtonType backType = new ButtonType(app.text("recovery.quiz.back"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(confirmType, backType);
        Node confirmButton = dialog.getDialogPane().lookupButton(confirmType);
        for (int i = 0; i < fields.size(); i++) {
            Node next = i + 1 < fields.size() ? fields.get(i + 1) : null;
            fields.get(i).setOnAction(e -> {
                if (next != null) {
                    next.requestFocus();
                } else {
                    ((Button) confirmButton).fire();
                }
            });
        }
        confirmButton.addEventFilter(ActionEvent.ACTION, event -> {
            List<String> typed = fields.stream().map(TextField::getText).toList();
            if (!RecoveryPhraseQuiz.check(words, positions, typed)) {
                error.setText(app.text("recovery.quiz.wrong"));
                event.consume();
            }
        });
        Platform.runLater(() -> fields.get(0).requestFocus());

        Optional<ButtonType> result = dialog.showAndWait();
        return result.isPresent() && result.get() == confirmType;
    }

    /** A tela da frase em si (5 s + caixinha). true = "Continuar"; false = fechou. */
    private boolean showRecoveryPhraseOnce(List<String> words) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(MainApp.APP_NAME + " - " + app.text("recovery.create.title"));
        dialog.setHeaderText(app.text("recovery.create.title"));
        app.styleDialog(dialog);

        Label intro = new Label(app.text("recovery.create.intro"));
        intro.setWrapText(true);
        intro.setMaxWidth(440);

        GridPane grid = new GridPane();
        grid.setHgap(24);
        grid.setVgap(6);
        grid.setPadding(new Insets(12));
        grid.getStyleClass().add("detail-card");
        for (int i = 0; i < words.size(); i++) {
            Label num = new Label((i + 1) + ".");
            num.getStyleClass().add("detail-field-label");
            Label word = new Label(words.get(i));
            word.getStyleClass().add("detail-value-mono");
            HBox pair = new HBox(6, num, word);
            grid.add(pair, i / 5, i % 5);
        }

        Label warning = new Label(app.text("recovery.create.warning"));
        warning.getStyleClass().add("security-result-pwned");
        warning.setWrapText(true);
        warning.setMaxWidth(440);

        Button printBtn = new Button(app.text("recovery.print"));
        printBtn.getStyleClass().add("button-outline");
        printBtn.setOnAction(e -> printRecoveryPhrase(words));

        CheckBox savedCheck = new CheckBox(app.text("recovery.confirm.checkbox"));
        savedCheck.setWrapText(true);

        Label waitLabel = new Label();
        waitLabel.getStyleClass().add("field-help");

        VBox content = new VBox(14, intro, grid, warning, printBtn, savedCheck, waitLabel);
        content.setMaxWidth(460);
        dialog.getDialogPane().setContent(content);

        ButtonType continueType = new ButtonType(app.text("recovery.continue"), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().add(continueType);
        Node continueButton = dialog.getDialogPane().lookupButton(continueType);
        continueButton.setDisable(true);

        // Trava de 5 segundos: um relógio de 1 em 1 segundo, só pra mostrar a
        // contagem regressiva — parecido com o countdown de bloqueio de
        // tentativas em unlockExistingVault().
        int[] secondsLeft = {5};
        waitLabel.setText(app.text("recovery.wait", secondsLeft[0]));
        Timeline countdown = new Timeline(new KeyFrame(Duration.seconds(1), e -> {
            secondsLeft[0]--;
            waitLabel.setText(secondsLeft[0] > 0 ? app.text("recovery.wait", secondsLeft[0]) : "");
        }));
        countdown.setCycleCount(5);
        Runnable sync = () -> continueButton.setDisable(secondsLeft[0] > 0 || !savedCheck.isSelected());
        countdown.setOnFinished(e -> sync.run());
        savedCheck.selectedProperty().addListener((o, a, b) -> sync.run());
        countdown.play();

        Optional<ButtonType> result = dialog.showAndWait();
        countdown.stop();
        return result.isPresent() && result.get() == continueType;
    }

    /**
     * Botão "Imprimir / Salvar como PDF" da tela da frase de recuperação.
     *
     * Usa javafx.print — já faz parte do JavaFX, sem biblioteca nova — e o
     * próprio diálogo de impressão do Windows já oferece "Microsoft Print to
     * PDF" como impressora, então dá pra gerar um PDF de verdade sem sair do
     * app nem abrir navegador nenhum. A página impressa é um Node PRÓPRIO,
     * simples e claro (fundo branco, texto preto) — não reaproveita o tema
     * escuro da tela, que gastaria tinta/toner à toa e ficaria estranho em PDF.
     */
    private void printRecoveryPhrase(List<String> words) {
        PrinterJob job = PrinterJob.createPrinterJob();
        if (job == null) {
            app.dialogs().error(app.text("recovery.print.unavailable"));
            return;
        }
        if (!job.showPrintDialog(app.window())) {
            return; // usuário cancelou o diálogo de impressão
        }
        try {
            Region page = buildRecoveryPrintPage(words);
            // Precisa estar numa Scene para o CSS/layout serem calculados —
            // esta Scene nunca é mostrada, só existe pra isso.
            new Scene(page);
            page.applyCss();
            page.layout();
            boolean ok = job.printPage(page);
            if (ok) {
                job.endJob();
            } else {
                job.cancelJob();
                app.dialogs().error(app.text("recovery.print.failed"));
            }
        } catch (RuntimeException e) {
            AppLog.plain("falha ao imprimir a frase de recuperação", e);
            app.dialogs().error(app.text("recovery.print.failed"));
        }
    }

    /** Monta a página impressa: fundo branco, texto preto, sem depender do tema do app. */
    private Region buildRecoveryPrintPage(List<String> words) {
        VBox page = new VBox(16);
        page.setStyle("-fx-background-color: white; -fx-padding: 40px;");
        page.setPrefWidth(560);

        Label title = new Label(app.text("recovery.print.doc.title"));
        title.setStyle("-fx-font-size: 20px; -fx-font-weight: bold; -fx-text-fill: black;");

        String today = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy").format(java.time.LocalDate.now());
        Label date = new Label(app.text("recovery.print.doc.date", today));
        date.setStyle("-fx-text-fill: #333333; -fx-font-size: 12px;");

        Label intro = new Label(app.text("recovery.print.doc.intro"));
        intro.setWrapText(true);
        intro.setMaxWidth(480);
        intro.setStyle("-fx-text-fill: black; -fx-font-size: 13px;");

        GridPane grid = new GridPane();
        grid.setHgap(30);
        grid.setVgap(10);
        grid.setPadding(new Insets(10, 0, 10, 0));
        // O JavaFX só usa a primeira fonte da lista, e o Linux não tem a Consolas (ver linux.css).
        String mono = System.getProperty("os.name", "").startsWith("Linux") ? "monospace" : "'Consolas','Courier New',monospace";
        for (int i = 0; i < words.size(); i++) {
            Label line = new Label((i + 1) + ". " + words.get(i));
            line.setStyle("-fx-text-fill: black; -fx-font-family: " + mono + "; -fx-font-size: 15px;");
            grid.add(line, i / 5, i % 5);
        }

        Label footer = new Label(app.text("recovery.print.doc.footer"));
        footer.setWrapText(true);
        footer.setMaxWidth(480);
        footer.setStyle("-fx-text-fill: #7a1f1f; -fx-font-size: 12px; -fx-font-weight: bold;");

        page.getChildren().addAll(title, date, intro, grid, footer);
        return page;
    }
}
