package com.revolkov.vault;

import com.revolkov.vault.service.AppLog;
import com.revolkov.vault.service.BrowserPairing;
import com.revolkov.vault.service.PasswordStorage;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * As extensões de navegador pareadas com o cofre (ver bridge.BridgeServer):
 * a janela que pede a aprovação com o código, e gravar, listar e remover
 * pareamentos. Os pareamentos moram dentro do cofre cifrado (BrowserPairing).
 */
final class BrowserPairings {

    private final AppContext app;
    private final Runnable dropConnections;

    BrowserPairings(AppContext app, Runnable dropConnections) {
        this.app = app;
        this.dropConnections = dropConnections;
    }

    /** Os pareamentos do cofre aberto; vazio com ele bloqueado. Pode ser chamado de qualquer thread. */
    List<BrowserPairing> current() {
        PasswordStorage s = app.storage();
        if (s == null) {
            return List.of();
        }
        try {
            return s.browserPairings();
        } catch (RuntimeException e) {
            return List.of(); // cofre trocando bem nesta hora: na próxima tentativa lê de novo
        }
    }

    /** "Firefox" ou "Chrome / Edge / Opera", conforme quem pareou. */
    String browserName(BrowserPairing p) {
        String key = "firefox".equals(p.browser()) ? "bridge.browser.firefox" : "bridge.browser.chromium";
        return app.text(key);
    }

    /**
     * Pergunta à pessoa (na thread da tela) se pareia, mostrando o código que
     * a extensão também mostra. Aprovado, grava no cofre; o futuro completa com
     * true só se gravou. Se o servidor desistir (tempo esgotado), cancela o
     * futuro e a janela fecha sozinha. O botão padrão é Recusar.
     */
    CompletableFuture<Boolean> approve(BrowserPairing pairing, String sas) {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            if (result.isDone()) {
                return;
            }
            Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
            app.styleDialog(alert);
            alert.initOwner(app.window());
            alert.setTitle(app.text("bridge.pair.title"));
            alert.setHeaderText(app.text("bridge.pair.header"));
            Label who = new Label(app.text("bridge.pair.who", browserName(pairing), pairing.label()));
            who.setWrapText(true);
            Label code = new Label(sas.substring(0, 3) + " " + sas.substring(3));
            code.getStyleClass().add("pair-code");
            code.setAccessibleText(String.join(" ", sas.split("")));
            Label explain = new Label(app.text("bridge.pair.explain"));
            explain.setWrapText(true);
            VBox content = new VBox(12, who, code, explain);
            content.setAlignment(Pos.CENTER_LEFT);
            content.setPrefWidth(420);
            alert.getDialogPane().setContent(content);
            ButtonType approve = new ButtonType(app.text("bridge.pair.approve"), ButtonBar.ButtonData.OK_DONE);
            ButtonType refuse = new ButtonType(app.text("bridge.pair.refuse"), ButtonBar.ButtonData.CANCEL_CLOSE);
            alert.getButtonTypes().setAll(approve, refuse);
            // Enter não aprova: o padrão é recusar, aprovar exige clicar.
            ((Button) alert.getDialogPane().lookupButton(approve)).setDefaultButton(false);
            ((Button) alert.getDialogPane().lookupButton(refuse)).setDefaultButton(true);
            result.whenComplete((r, e) -> Platform.runLater(alert::close));
            alert.setOnHidden(e -> {
                if (result.isDone()) {
                    return;
                }
                boolean ok = alert.getResult() == approve && save(pairing);
                result.complete(ok);
            });
            app.window().toFront();
            alert.show();
        });
        return result;
    }

    private boolean save(BrowserPairing pairing) {
        PasswordStorage s = app.storage();
        if (s == null) {
            return false;
        }
        try {
            List<BrowserPairing> all = new ArrayList<>(s.browserPairings());
            all.add(pairing);
            s.saveBrowserPairings(all);
            app.status(app.text("bridge.pair.done", browserName(pairing)), true);
            app.refreshIfShown("settings");
            return true;
        } catch (IOException | RuntimeException e) {
            AppLog.plain("pareamento com o navegador não foi gravado", e);
            app.dialogs().error(app.text("bridge.pair.failed"));
            return false;
        }
    }

    /** Tira um pareamento do cofre e derruba as conexões abertas. false = não gravou. */
    boolean remove(String pairingId) {
        PasswordStorage s = app.storage();
        if (s == null) {
            return false;
        }
        try {
            List<BrowserPairing> kept = new ArrayList<>(s.browserPairings());
            kept.removeIf(p -> p.id().equals(pairingId));
            s.saveBrowserPairings(kept);
            dropConnections.run();
            return true;
        } catch (IOException | RuntimeException e) {
            AppLog.plain("pareamento com o navegador não foi removido", e);
            app.dialogs().error(app.text("bridge.remove.failed"));
            return false;
        }
    }

    /**
     * Depois de mudar QUEM abre o cofre (senha mestre trocada, backup
     * restaurado, recuperação pela frase): nenhuma extensão pareada antes
     * continua valendo. true = havia alguma e foram removidas.
     */
    boolean revokeAll() {
        PasswordStorage s = app.storage();
        if (s == null || current().isEmpty()) {
            return false;
        }
        try {
            s.saveBrowserPairings(List.of());
            dropConnections.run();
            return true;
        } catch (IOException | RuntimeException e) {
            AppLog.plain("pareamentos com o navegador não foram revogados", e);
            app.dialogs().error(app.text("bridge.remove.failed"));
            return false;
        }
    }
}
