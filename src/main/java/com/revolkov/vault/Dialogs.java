package com.revolkov.vault;

import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;

/**
 * Diálogos simples do app (erro, aviso, informação), sempre com o tema e o
 * ícone, e as regras comuns a todas as confirmações.
 */
final class Dialogs {

    private final AppContext app;

    Dialogs(AppContext app) {
        this.app = app;
    }

    /**
     * Substitui alert.setContentText(texto) nos Alerts do app.
     *
     * O Label padrão que setContentText() cria não quebra linha dentro da
     * largura inicial calculada para o diálogo — textos mais longos apareciam
     * cortados com "..." em vez de ocupar mais de uma linha. Um Label próprio,
     * com wrapText ligado e uma largura máxima definida, resolve isso.
     *
     * A classe "content" é a mesma que o Label padrão do Alert receberia —
     * é o que faz a regra ".dialog-pane .content.label" do CSS (cor do texto
     * no tema claro/escuro) continuar valendo igual.
     */
    static void setWrappingContent(Alert alert, String text) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMaxWidth(360);
        label.getStyleClass().add("content");
        alert.getDialogPane().setContent(label);
    }

    /**
     * Em confirmações de ação sem volta, Enter (botão padrão) é Cancelar: a
     * ação precisa de um clique de propósito, não de um Enter apressado.
     */
    static void enterCancels(DialogPane pane, ButtonType action, ButtonType cancel) {
        ((Button) pane.lookupButton(action)).setDefaultButton(false);
        ((Button) pane.lookupButton(cancel)).setDefaultButton(true);
    }

    void error(String message) {
        show(Alert.AlertType.ERROR, null, message);
    }

    void warning(String header, String message) {
        show(Alert.AlertType.WARNING, header, message);
    }

    void info(String header, String message) {
        show(Alert.AlertType.INFORMATION, header, message);
    }

    private void show(Alert.AlertType type, String header, String message) {
        Alert alert = new Alert(type);
        if (header != null) {
            alert.setHeaderText(header);
        }
        setWrappingContent(alert, message);
        app.styleDialog(alert);
        alert.showAndWait();
    }
}
