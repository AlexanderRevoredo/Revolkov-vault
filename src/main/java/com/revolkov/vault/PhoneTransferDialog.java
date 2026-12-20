package com.revolkov.vault;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.revolkov.vault.service.AppLog;
import com.revolkov.vault.service.QrTransfer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Pos;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/**
 * "Enviar para o celular": mostra o cofre como QR codes em ciclo, para o app
 * do celular filmar (ver QrTransfer). Sem rede nenhuma. O que passa é um
 * backup cifrado com a senha mestre: o celular pede essa senha para abrir.
 *
 * Pede a senha mestre antes, como o backup em arquivo: quem achar o app
 * aberto não leva o cofre só apontando um celular para a tela.
 */
final class PhoneTransferDialog {

    /** Tempo de cada quadro na tela: rápido o bastante, lento o bastante para câmeras comuns. */
    private static final Duration FRAME_TIME = Duration.millis(220);
    private static final int QR_SIZE = 440;

    private final AppContext app;

    PhoneTransferDialog(AppContext app) {
        this.app = app;
    }

    void show() {
        if (!app.confirmMasterPassword(app.text("phone.confirm"))) {
            return;
        }
        byte[] bytes = app.storage().transferBytes();
        List<Image> frames = new ArrayList<>();
        try {
            for (String frame : QrTransfer.encode(bytes, QrTransfer.DEFAULT_CHUNK)) {
                frames.add(render(frame));
            }
        } catch (WriterException | IllegalArgumentException e) {
            AppLog.plain("falha ao gerar os QR codes", e);
            app.dialogs().error(app.text("phone.failed"));
            return;
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }

        ImageView view = new ImageView(frames.get(0));
        // Sem reescala: cada módulo do QR ocupa um número inteiro de pixels (nítido para a câmera).
        view.setSmooth(false);
        // Fundo branco sempre (também no tema escuro): câmera lê melhor.
        StackPane qr = new StackPane(view);
        qr.getStyleClass().add("phone-qr");
        Label progress = new Label(app.text("phone.progress", 1, frames.size()));
        progress.getStyleClass().add("field-help");

        Label title = new Label(app.text("phone.title"));
        title.getStyleClass().add("backup-card-title-secondary");
        Label steps = new Label(app.text("phone.steps"));
        steps.setWrapText(true);
        steps.getStyleClass().add("backup-desc");
        Label note = new Label(app.text("phone.note"));
        note.setWrapText(true);
        note.getStyleClass().add("field-help");

        VBox box = new VBox(14, title, steps, qr, progress, note);
        box.setAlignment(Pos.TOP_CENTER);
        box.setMaxWidth(QR_SIZE + 40);
        box.setPrefWidth(QR_SIZE + 40);

        int[] at = {0};
        Timeline cycle = new Timeline(new KeyFrame(FRAME_TIME, e -> {
            at[0] = (at[0] + 1) % frames.size();
            view.setImage(frames.get(at[0]));
            progress.setText(app.text("phone.progress", at[0] + 1, frames.size()));
        }));
        cycle.setCycleCount(Timeline.INDEFINITE);

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(app.text("phone.window"));
        dialog.getDialogPane().setContent(box);
        dialog.getDialogPane().getButtonTypes().add(new ButtonType(app.text("phone.close"), ButtonType.CLOSE.getButtonData()));
        app.styleDialog(dialog);
        dialog.setOnShown(e -> cycle.play());
        dialog.setOnHidden(e -> {
            cycle.stop();
            frames.clear();
        });
        dialog.showAndWait();
    }

    private static Image render(String text) throws WriterException {
        BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, Map.of(
                EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.L,
                EncodeHintType.MARGIN, 3));
        int scale = Math.max(2, (QR_SIZE + m.getWidth() - 1) / m.getWidth());
        WritableImage img = new WritableImage(m.getWidth() * scale, m.getHeight() * scale);
        PixelWriter w = img.getPixelWriter();
        for (int y = 0; y < m.getHeight(); y++) {
            for (int x = 0; x < m.getWidth(); x++) {
                int argb = m.get(x, y) ? 0xFF000000 : 0xFFFFFFFF;
                for (int dy = 0; dy < scale; dy++) {
                    for (int dx = 0; dx < scale; dx++) {
                        w.setArgb(x * scale + dx, y * scale + dy, argb);
                    }
                }
            }
        }
        return img;
    }
}
