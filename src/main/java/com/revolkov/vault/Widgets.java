package com.revolkov.vault;

import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.service.AppLog;
import com.revolkov.vault.service.Monogram;
import com.revolkov.vault.service.SiteUrl;
import com.revolkov.vault.ui.AppIcons;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;

/**
 * Peças visuais pequenas usadas em várias partes da interface (lista,
 * painel de detalhes, formulário, páginas). Não guardam estado e não
 * dependem do app — só do que recebem.
 */
final class Widgets {

    private Widgets() {
    }

    /**
     * Botão só-ícone (copiar conta, mostrar/ocultar senha). Sem texto visível,
     * então a dica e o nome acessível (leitor de tela) dizem o que ele faz.
     * Área de clique de 34x34, igual à altura dos botões com texto.
     */
    static Button iconButton(String iconPath, String label, Runnable action) {
        Button b = new Button();
        b.setGraphic(AppIcons.icon(iconPath, 18));
        b.getStyleClass().add("icon-button");
        b.setTooltip(new Tooltip(label));
        b.setAccessibleText(label);
        b.setMinWidth(Region.USE_PREF_SIZE);
        b.setOnAction(e -> action.run());
        return b;
    }

    /**
     * Uma linha "rótulo — valor — [ações]" do cartão de detalhes. Todas as
     * linhas partilham o mesmo esqueleto: rótulo com largura fixa à esquerda,
     * valor que cresce e ocupa o meio, ações alinhadas à direita. É o que faz
     * conta, senha e site ficarem alinhados na vertical.
     */
    static Region detailRow(String label, Node value, Node... trailing) {
        Label l = new Label(label);
        l.getStyleClass().add("detail-field-label");
        // Largura FIXA do rótulo: é o que alinha os valores de todas as linhas.
        l.setMinWidth(88);
        l.setPrefWidth(88);
        l.setMaxWidth(88);
        HBox row = new HBox(10, l);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("detail-row");
        if (value != null) {
            HBox.setHgrow(value, Priority.ALWAYS);
            if (value instanceof Region region) {
                region.setMaxWidth(Double.MAX_VALUE);
            }
            row.getChildren().add(value);
        } else {
            Region gap = new Region();
            HBox.setHgrow(gap, Priority.ALWAYS);
            row.getChildren().add(gap);
        }
        for (Node n : trailing) {
            if (n != null) {
                row.getChildren().add(n);
            }
        }
        return row;
    }

    /** Valor de uma linha do cartão: cortado com "..." e dica com o texto inteiro. */
    static Label detailValue(String text, boolean placeholder) {
        Label v = new Label(text);
        v.getStyleClass().add(placeholder ? "detail-value-placeholder" : "detail-value");
        v.setMinWidth(0);
        if (!placeholder) {
            tooltipWhenTruncated(v);
        }
        return v;
    }

    /**
     * Mostra o texto completo numa dica SÓ quando ele não coube e foi cortado
     * com "...". Mede o texto com a mesma fonte do rótulo e compara com a
     * largura disponível, refazendo a conta quando a largura muda.
     */
    static void tooltipWhenTruncated(Label label) {
        Tooltip tip = new Tooltip();
        tip.textProperty().bind(label.textProperty());
        tip.setWrapText(true);
        tip.setMaxWidth(480);
        Runnable check = () -> {
            javafx.scene.text.Text probe = new javafx.scene.text.Text(label.getText());
            probe.setFont(label.getFont());
            double available = label.getWidth() - label.snappedLeftInset() - label.snappedRightInset();
            boolean truncated = label.getWidth() > 0 && probe.getLayoutBounds().getWidth() > available + 0.5;
            label.setTooltip(truncated ? tip : null);
        };
        label.widthProperty().addListener((o, a, b) -> check.run());
        label.textProperty().addListener((o, a, b) -> check.run());
        label.fontProperty().addListener((o, a, b) -> check.run());
    }

    /**
     * Avatar de uma credencial: monograma gerado aqui mesmo (iniciais + cor
     * da paleta própria — ver Monogram), sem logotipo de terceiros. Depende só
     * do nome do serviço, então é igual na lista, nos detalhes e depois de
     * reiniciar. Três letras (siglas como "DIO") usam uma fonte um pouco menor.
     */
    static Region avatar(PasswordEntry e, String sizeStyleClass) {
        if (e.isNote()) {
            // Nota segura: um selo próprio (folha com linhas), não as iniciais.
            Label note = new Label();
            note.setGraphic(AppIcons.icon(AppIcons.NOTE, "detail-monogram".equals(sizeStyleClass) ? 26 : 18,
                    "app-icon-on-avatar"));
            note.getStyleClass().addAll(sizeStyleClass, "monogram-note");
            note.setMinSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
            note.setAccessibleRole(javafx.scene.AccessibleRole.NODE);
            return note;
        }
        String initials = Monogram.initials(e.getService());
        Label mono = new Label(initials);
        mono.getStyleClass().add(sizeStyleClass);
        if (initials.length() >= 3) {
            mono.getStyleClass().add(sizeStyleClass + "-3");
        }
        mono.setStyle(monogramColors(Monogram.color(e.getService())));
        mono.setMinSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        // O nome do serviço já está ao lado; o selo é só decoração.
        mono.setAccessibleRole(javafx.scene.AccessibleRole.NODE);
        return mono;
    }

    /**
     * Tom suave da cor do serviço, como no celular: fundo translúcido e letra
     * na mesma cor, clareada no escuro e escurecida no claro. Vai como
     * variáveis de CSS (-mono-bg-dark, -mono-ink-light...) e cada tema
     * (style.css / light.css) escolhe as suas.
     */
    static String monogramColors(String hex) {
        javafx.scene.paint.Color base;
        try {
            base = javafx.scene.paint.Color.web(hex);
        } catch (IllegalArgumentException ex) {
            base = javafx.scene.paint.Color.GRAY;
        }
        return "-mono-bg-dark: " + css(base, 0.24) + ";"
                + " -mono-ink-dark: " + css(base.interpolate(javafx.scene.paint.Color.WHITE, 0.5), 1) + ";"
                + " -mono-bg-light: " + css(base, 0.15) + ";"
                + " -mono-ink-light: " + css(base.interpolate(javafx.scene.paint.Color.BLACK, 0.2), 1) + ";";
    }

    private static String css(javafx.scene.paint.Color c, double alpha) {
        return String.format(java.util.Locale.ROOT, "rgba(%d, %d, %d, %.2f)",
                Math.round(c.getRed() * 255), Math.round(c.getGreen() * 255), Math.round(c.getBlue() * 255), alpha);
    }

    /**
     * Rótulo INVISÍVEL ligado a um campo, para o leitor de tela anunciar o
     * nome dele. Em campos de texto e seletores, a UI Automation do Windows
     * (Narrador) só usa o rótulo ligado (labelFor) — setAccessibleText e o
     * texto de exemplo não viram nome. Quem chama põe o rótulo no layout,
     * perto do campo; ele não ocupa espaço.
     */
    static Label screenReaderLabel(String name, Node target) {
        Label l = new Label(name);
        l.setLabelFor(target);
        l.setVisible(false);
        l.setManaged(false);
        return l;
    }

    /** Abre no navegador um endereço já validado por {@link SiteUrl#browsable}. */
    static void openExternal(java.net.URI uri) {
        try {
            com.revolkov.vault.service.SystemOpener.browse(uri);
        } catch (Exception e) {
            AppLog.plain("falha ao abrir a URL no navegador", e);
        }
    }
}
