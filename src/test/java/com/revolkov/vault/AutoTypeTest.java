package com.revolkov.vault;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;

import org.junit.jupiter.api.Test;

class AutoTypeTest {

    @Test
    void gnomeListRoundTripKeepsOtherShortcuts() {
        List<String> paths = AutoType.parseList("['/org/a/custom0/', '/org/a/custom1/']");
        assertEquals(List.of("/org/a/custom0/", "/org/a/custom1/"), paths);
        assertEquals("['/org/a/custom0/', '/org/a/custom1/']", AutoType.formatList(paths));
        assertTrue(AutoType.parseList("@as []").isEmpty());
        assertEquals("@as []", AutoType.formatList(List.of()));
    }

    @Test
    void gnomeAcceleratorFormat() {
        KeyCombination ctrlAltV = new KeyCodeCombination(KeyCode.V, KeyCombination.CONTROL_DOWN, KeyCombination.ALT_DOWN);
        assertEquals("<Control><Alt>v", Shortcuts.gnomeAccelerator(ctrlAltV).orElseThrow());
        KeyCombination superF5 = new KeyCodeCombination(KeyCode.F5, KeyCombination.META_DOWN);
        assertEquals("<Super>F5", Shortcuts.gnomeAccelerator(superF5).orElseThrow());
        KeyCombination shiftDigit = new KeyCodeCombination(KeyCode.DIGIT1, KeyCombination.CONTROL_DOWN, KeyCombination.SHIFT_DOWN);
        assertEquals("<Control><Shift>1", Shortcuts.gnomeAccelerator(shiftDigit).orElseThrow());
        assertTrue(Shortcuts.gnomeAccelerator(new KeyCodeCombination(KeyCode.COMMA, KeyCombination.CONTROL_DOWN)).isEmpty());
    }

    @Test
    void triggerCommandQuotesThePath() {
        String cmd = AutoType.triggerCommand();
        assertTrue(cmd.startsWith("touch \"") && cmd.endsWith("autotype.request\""), cmd);
    }

    private static com.revolkov.vault.model.PasswordEntry login(String service, String url) {
        return new com.revolkov.vault.model.PasswordEntry(service, "a@b.c", "x", url, "", true, true, true, true, 16);
    }

    @Test
    void windowTitleGuessesTheSite() {
        String title = "Entrar no GitHub · GitHub — Mozilla Firefox";
        assertEquals(2, AutoType.titleScore(login("GitHub", ""), title));
        assertEquals(1, AutoType.titleScore(login("Conta de trabalho", "https://github.com/login"), title));
        assertEquals(0, AutoType.titleScore(login("Nubank", "nubank.com.br"), title));
        assertEquals(0, AutoType.titleScore(login("GitHub", ""), ""));
        assertEquals("google", AutoType.siteName("https://accounts.google.com/signin"));
        assertEquals("nubank", AutoType.siteName("nubank.com.br"));
        assertEquals("github", AutoType.siteName("github.com"));
    }
}
