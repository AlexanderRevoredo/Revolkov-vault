package com.revolkov.vault.ui;

import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.SVGPath;

/**
 * Ícones de traço do próprio REVOLKOV VAULT, desenhados aqui (geometria
 * simples numa grade de 24x24) — nenhum arquivo nem fonte de ícones de
 * terceiros, então não há licença a acompanhar. Todos usam o mesmo traço
 * (espessura, pontas e cantos arredondados), definidos no CSS pela classe
 * "app-icon"; a cor também vem do CSS, para seguir o tema claro/escuro.
 */
public final class AppIcons {

    /** Dois retângulos sobrepostos: copiar. */
    public static final String COPY =
            "M9 8h10a1 1 0 0 1 1 1v11a1 1 0 0 1 -1 1H9a1 1 0 0 1 -1 -1V9a1 1 0 0 1 1 -1z"
            + "M16 8V4a1 1 0 0 0 -1 -1H5a1 1 0 0 0 -1 1v11a1 1 0 0 0 1 1h3";
    /** Olho aberto: mostrar senha. */
    public static final String EYE =
            "M2 12C4.5 7 8 5 12 5s7.5 2 10 7c-2.5 5 -6 7 -10 7s-7.5 -2 -10 -7z"
            + "M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0 -6z";
    /** Olho riscado: ocultar senha. */
    public static final String EYE_OFF = EYE + "M4 4L20 20";
    /** Três pontos: mais ações. Desenhado como pontos de traço curto. */
    public static final String MORE = "M5.5 12h0.01M12 12h0.01M18.5 12h0.01";
    /** Triângulo de atenção. */
    public static final String WARNING = "M12 3.8L2.8 19.5h18.4z M12 9.5v4.5 M12 17h0.01";
    /** Visto: resultado limpo. */
    public static final String CHECK = "M4.5 12.5l4.5 4.5L19.5 7";
    /** Círculo com "i": informação / ainda não verificado. */
    public static final String INFO = "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0 -18z M12 11v5 M12 7.8h0.01";

    /** Folha com a ponta dobrada: arquivo de backup. */
    public static final String FILE = "M7 3h7l5 5v12a1 1 0 0 1 -1 1H7a1 1 0 0 1 -1 -1V4a1 1 0 0 1 1 -1z M14 3v5h5";
    /** Relógio com seta voltando: restaurar uma cópia anterior. */
    public static final String RESTORE =
            "M4 12a8 8 0 1 0 2.3 -5.6 M4 4v4.5h4.5 M12 8v4.5l3 2";
    /** Duas setas opostas: trazer de outro lugar (importar). */
    public static final String SWAP = "M4 8h15 M15 4l4 4 -4 4 M20 16H5 M9 12l-4 4 4 4";

    /** Estrela de cinco pontas: favorita. Preenchida pela classe "app-icon-star-on". */
    public static final String STAR =
            "M12 3.6l2.6 5.3l5.8 0.85l-4.2 4.1l1 5.8L12 16.9l-5.2 2.75l1 -5.8l-4.2 -4.1l5.8 -0.85z";

    // --- Navegação ---
    /** Cofre (porta com fechadura redonda): Meu cofre. */
    public static final String VAULT = "M5 4h14a1 1 0 0 1 1 1v13a1 1 0 0 1 -1 1H5a1 1 0 0 1 -1 -1V5a1 1 0 0 1 1 -1z"
            + "M12 8.5a3 3 0 1 0 0 6a3 3 0 1 0 0 -6z M12 11.5h0.01 M7 19v1.5 M17 19v1.5";
    /** Escudo: Segurança. */
    public static final String SHIELD = "M12 3l7.5 3v5.5c0 4.6 -3.2 8 -7.5 9.5c-4.3 -1.5 -7.5 -4.9 -7.5 -9.5V6z M9 12l2 2 4 -4";
    /** Caixa de arquivo: Backups. */
    public static final String ARCHIVE = "M3.5 5h17v4h-17z M5 9v10a1 1 0 0 0 1 1h12a1 1 0 0 0 1 -1V9 M10 13h4";
    /** Lixeira. */
    public static final String PHONE = "M8 2.5h8a1.5 1.5 0 0 1 1.5 1.5v16a1.5 1.5 0 0 1 -1.5 1.5h-8a1.5 1.5 0 0 1 -1.5 -1.5v-16a1.5 1.5 0 0 1 1.5 -1.5z M11 18.5h2";

    public static final String TRASH = "M4 7h16 M9.5 7V4.5h5V7 M6.5 7l1 13h9l1 -13 M10 11v5.5 M14 11v5.5";
    /** Engrenagem simples: Configurações. */
    public static final String GEAR = "M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0 -6z M12 2.8v3 M12 18.2v3 M2.8 12h3 M18.2 12h3"
            + "M5.5 5.5l2.1 2.1 M16.4 16.4l2.1 2.1 M5.5 18.5l2.1 -2.1 M16.4 7.6l2.1 -2.1";
    /** Círculo com "?": Ajuda. */
    public static final String HELP = "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0 -18z"
            + "M9.6 9.4a2.5 2.5 0 1 1 3.4 2.4c-0.6 0.3 -1 0.8 -1 1.5v0.4 M12 16.8h0.01";
    /** Cadeado: bloquear. */
    public static final String LOCK = "M6 11h12a1 1 0 0 1 1 1v8a1 1 0 0 1 -1 1H6a1 1 0 0 1 -1 -1v-8a1 1 0 0 1 1 -1z"
            + "M8 11V7.5a4 4 0 0 1 8 0V11 M12 15v2.2";

    /** Folha com linhas de texto: nota segura. */
    public static final String NOTE = "M6 3h12a1 1 0 0 1 1 1v16a1 1 0 0 1 -1 1H6a1 1 0 0 1 -1 -1V4a1 1 0 0 1 1 -1z"
            + "M8.5 8h7M8.5 12h7M8.5 16h4";
    /** X: remover. */
    public static final String CLOSE = "M6.5 6.5l11 11M17.5 6.5l-11 11";

    private AppIcons() {
    }

    /** Ícone com o tamanho pedido (em px), mantendo a caixa de 24x24 proporcional. */
    public static Node icon(String pathData, double size) {
        return icon(pathData, size, "app-icon");
    }

    public static Node icon(String pathData, double size, String styleClass) {
        SVGPath path = new SVGPath();
        path.setContent(pathData);
        path.getStyleClass().add(styleClass);
        // Caixa invisível de 24x24: todos os ícones ocupam exatamente o mesmo
        // espaço, mesmo que o desenho de um seja menor que o de outro.
        Rectangle box = new Rectangle(0, 0, 24, 24);
        box.setFill(Color.TRANSPARENT);
        box.setStroke(null);
        Group inner = new Group(box, path);
        double scale = size / 24.0;
        inner.setScaleX(scale);
        inner.setScaleY(scale);
        Group outer = new Group(inner);
        outer.setFocusTraversable(false);
        outer.setMouseTransparent(true);
        return outer;
    }

    /** Setinha do "mostrar/ocultar": ▸ fechado, ▾ aberto. */
    public static Node disclosureArrow(boolean open) {
        javafx.scene.shape.Polygon p = open
                ? new javafx.scene.shape.Polygon(0, 0, 9, 0, 4.5, 6)
                : new javafx.scene.shape.Polygon(0, 0, 6, 4.5, 0, 9);
        p.getStyleClass().add("disclosure-arrow");
        return p;
    }
}
