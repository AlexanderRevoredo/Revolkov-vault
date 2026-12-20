package com.revolkov.vault;

import com.revolkov.vault.service.UserPreferences;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;

import java.util.Locale;
import java.util.Optional;

/**
 * Atalhos de teclado que a pessoa pode trocar (página Ajuda). Ficam em
 * settings.properties; sem escolha gravada, vale o padrão.
 */
final class Shortcuts {

    enum Action {
        SEARCH("search", "Shortcut+F", "shortcuts.general.search", false),
        NEW("new", "Shortcut+N", "shortcuts.general.new", false),
        LOCK("lock", "Shortcut+L", "nav.lock", false),
        HELP("help", "F1", "shortcuts.general.help", false),
        /** Global: funciona com o app em segundo plano (ver AutoType). */
        AUTOTYPE("autotype", "Ctrl+Alt+V", "shortcuts.autotype", true);

        final String id;
        final String defaultValue;
        final String labelKey;
        final boolean global;

        Action(String id, String defaultValue, String labelKey, boolean global) {
            this.id = id;
            this.defaultValue = defaultValue;
            this.labelKey = labelKey;
            this.global = global;
        }
    }

    private Shortcuts() {
    }

    static KeyCombination get(Action a) {
        String saved = UserPreferences.loadShortcut(a.id);
        if (!saved.isEmpty()) {
            try {
                return KeyCombination.valueOf(saved);
            } catch (IllegalArgumentException | NullPointerException e) {
                // valor editado à mão e inválido: fica o padrão
            }
        }
        return KeyCombination.valueOf(a.defaultValue);
    }

    static void set(Action a, KeyCombination k) {
        UserPreferences.saveShortcut(a.id, k == null ? "" : k.getName());
    }

    static void resetAll() {
        for (Action a : Action.values()) {
            UserPreferences.saveShortcut(a.id, "");
        }
    }

    /** "Ctrl + Alt + V": como aparece nas teclas desenhadas da Ajuda. */
    static String display(KeyCombination k) {
        return k.getDisplayText().replace("+", " + ");
    }

    /**
     * A combinação de uma tecla apertada, ou vazio se ainda não serve: só um
     * modificador sozinho, ou uma tecla comum sem Ctrl/Alt/Super (atrapalharia
     * a digitação). Teclas de função (F1...F12) podem ir sozinhas.
     */
    static Optional<KeyCombination> fromEvent(KeyEvent e) {
        KeyCode code = e.getCode();
        if (code == null || code.isModifierKey() || code == KeyCode.UNDEFINED) {
            return Optional.empty();
        }
        boolean strongModifier = e.isControlDown() || e.isAltDown() || e.isMetaDown();
        if (!strongModifier && !code.isFunctionKey()) {
            return Optional.empty();
        }
        return Optional.of(new KeyCodeCombination(code,
                e.isShiftDown() ? KeyCombination.ModifierValue.DOWN : KeyCombination.ModifierValue.UP,
                e.isControlDown() ? KeyCombination.ModifierValue.DOWN : KeyCombination.ModifierValue.UP,
                e.isAltDown() ? KeyCombination.ModifierValue.DOWN : KeyCombination.ModifierValue.UP,
                e.isMetaDown() ? KeyCombination.ModifierValue.DOWN : KeyCombination.ModifierValue.UP,
                KeyCombination.ModifierValue.UP));
    }

    /** Outra ação que já usa esta combinação (para avisar em vez de duplicar). */
    static Optional<Action> conflict(Action editing, KeyCombination k) {
        for (Action a : Action.values()) {
            if (a != editing && same(get(a), k)) {
                return Optional.of(a);
            }
        }
        return Optional.empty();
    }

    private static boolean same(KeyCombination a, KeyCombination b) {
        return a.getDisplayText().equals(b.getDisplayText());
    }

    /**
     * Formato de atalho do GNOME ("&lt;Control&gt;&lt;Alt&gt;v"), para registrar o
     * atalho global. Vazio se a tecla não tem nome simples lá.
     */
    static Optional<String> gnomeAccelerator(KeyCombination k) {
        if (!(k instanceof KeyCodeCombination kc)) {
            return Optional.empty();
        }
        KeyCode code = kc.getCode();
        String key;
        if (code.isLetterKey()) {
            key = code.getName().toLowerCase(Locale.ROOT);
        } else if (code.isDigitKey() && code.getName().length() == 1) {
            key = code.getName();
        } else if (code.isFunctionKey()) {
            key = code.getName();
        } else if (code == KeyCode.SPACE) {
            key = "space";
        } else {
            return Optional.empty();
        }
        StringBuilder sb = new StringBuilder();
        boolean ctrl = kc.getControl() == KeyCombination.ModifierValue.DOWN
                || kc.getShortcut() == KeyCombination.ModifierValue.DOWN;
        if (ctrl) sb.append("<Control>");
        if (kc.getAlt() == KeyCombination.ModifierValue.DOWN) sb.append("<Alt>");
        if (kc.getShift() == KeyCombination.ModifierValue.DOWN) sb.append("<Shift>");
        if (kc.getMeta() == KeyCombination.ModifierValue.DOWN) sb.append("<Super>");
        return Optional.of(sb.append(key).toString());
    }
}
