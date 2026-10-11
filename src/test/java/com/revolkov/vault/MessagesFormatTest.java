package com.revolkov.vault;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.text.MessageFormat;
import java.util.Locale;
import java.util.ResourceBundle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Todo texto passa pelo MessageFormat (MainApp.tr), que trata apóstrofo como
 * aspas. tr() dobra os apóstrofos antes; aqui conferimos, para cada texto dos
 * três idiomas, que o apóstrofo continua na tela e que nenhum {0} sobra cru.
 */
class MessagesFormatTest {

    @ParameterizedTest
    @ValueSource(strings = {"pt", "en", "es"})
    void todoTextoFormataSemPerderApostrofoNemDeixarMarcadorCru(String lang) {
        Locale locale = Locale.of(lang);
        ResourceBundle bundle = ResourceBundle.getBundle("messages", locale);
        Object[] args = {1, 2, 3, 4}; // números servem tanto para {0} quanto para {0,number}
        for (String key : bundle.keySet()) {
            String raw = bundle.getString(key);
            String out = new MessageFormat(raw.replace("'", "''"), locale).format(args);
            assertEquals(raw.chars().filter(c -> c == '\'').count(), out.chars().filter(c -> c == '\'').count(),
                    lang + ":" + key);
            assertFalse(out.matches("(?s).*\\{\\d+.*\\}.*"), lang + ":" + key + " -> " + out);
        }
    }
}
