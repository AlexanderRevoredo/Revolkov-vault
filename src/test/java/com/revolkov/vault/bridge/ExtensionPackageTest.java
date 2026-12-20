package com.revolkov.vault.bridge;

import com.revolkov.vault.model.Json;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guarda as regras de segurança da extensão (browser-extension/) contra
 * mudanças distraídas: quem pode falar com o host nativo, quais permissões a
 * extensão pede, e que app, script de registro e manifestos concordam nos IDs.
 */
class ExtensionPackageTest {

    private static final Path EXT = Path.of("browser-extension");

    private static String read(String relative) throws Exception {
        return Files.readString(EXT.resolve(relative));
    }

    private static Set<String> stringsIn(String jsonArrayBody) {
        Set<String> out = new TreeSet<>();
        Matcher m = Pattern.compile("\"([^\"]+)\"").matcher(jsonArrayBody);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    private static String arrayField(String json, String field) {
        Matcher m = Pattern.compile("\"" + field + "\"\\s*:\\s*\\[([^\\]]*)\\]").matcher(json);
        assertTrue(m.find(), "campo ausente: " + field);
        return m.group(1);
    }

    @Test
    void idsDoAppBatemComOArquivoUsadoNoRegistro() throws Exception {
        String ids = read("extension-ids.json");
        assertEquals(BridgeConfig.HOST_NAME, Json.parseObject(ids).get("hostName"));
        assertEquals(new TreeSet<>(BridgeConfig.CHROMIUM_EXTENSION_IDS), stringsIn(arrayField(ids, "chromium")));
        assertEquals(new TreeSet<>(BridgeConfig.FIREFOX_EXTENSION_IDS), stringsIn(arrayField(ids, "firefox")));
    }

    @Test
    void chaveDoManifestoChromiumGeraOIdPermitido() throws Exception {
        Matcher m = Pattern.compile("\"key\"\\s*:\\s*\"([A-Za-z0-9+/=]+)\"").matcher(read("manifest.chromium.json"));
        assertTrue(m.find());
        byte[] h = MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(m.group(1)));
        StringBuilder id = new StringBuilder();
        for (int i = 0; i < 16; i++) {
            id.append((char) ('a' + ((h[i] >> 4) & 15))).append((char) ('a' + (h[i] & 15)));
        }
        assertTrue(BridgeConfig.CHROMIUM_EXTENSION_IDS.contains(id.toString()), id.toString());
    }

    @Test
    void idDoManifestoFirefoxEhOPermitido() throws Exception {
        Matcher m = Pattern.compile("\"id\"\\s*:\\s*\"([^\"]+)\"").matcher(read("manifest.firefox.json"));
        assertTrue(m.find());
        assertTrue(BridgeConfig.FIREFOX_EXTENSION_IDS.contains(m.group(1)));
    }

    @Test
    void manifestosPedemSoOMinimoENaoAbremPortasParaFora() throws Exception {
        for (String name : new String[]{"manifest.chromium.json", "manifest.firefox.json"}) {
            String manifest = read(name);
            assertEquals(Set.of("nativeMessaging", "activeTab", "scripting", "contextMenus"), stringsIn(arrayField(manifest, "permissions")), name);
            // Acesso fixo às páginas, nunca. Opcional (a pessoa liga as sugestões nos campos): só sites web.
            assertFalse(manifest.contains("\"host_permissions\""), name);
            assertEquals(Set.of("https://*/*", "http://*/*"), stringsIn(arrayField(manifest, "optional_host_permissions")), name);
            assertFalse(manifest.contains("web_accessible_resources"), name);
            assertFalse(manifest.contains("content_scripts"), name);
            assertFalse(manifest.contains("unsafe-eval") || manifest.contains("unsafe-inline"), name);
        }
        // Chromium: nenhuma outra extensão nem página pode conectar na nossa.
        assertTrue(read("manifest.chromium.json").matches("(?s).*\"externally_connectable\"\\s*:\\s*\\{\\s*\"ids\"\\s*:\\s*\\[\\s*]\\s*}.*"));
    }

    @Test
    void backgroundNaoEscutaOutrasExtensoesNemUsaHtmlDinamico() throws Exception {
        String bg = read("src/background.js");
        assertFalse(Pattern.compile("\\.on(Message|Connect)External").matcher(bg).find());
        assertTrue(bg.contains("isOwnPopup(sender)"));
        assertTrue(bg.contains("isOwnInlineScript(sender)"));
        for (String file : new String[]{"src/background.js", "src/popup.js", "src/inline.js"}) {
            String js = read(file);
            assertFalse(js.contains("innerHTML") || js.contains("eval(") || js.contains("new Function"), file);
        }
    }

    @Test
    void scriptDasPaginasUsaShadowFechadoSoCliqueDeVerdadeESoQuadroPrincipal() throws Exception {
        String inline = read("src/inline.js");
        assertTrue(inline.contains("attachShadow({ mode: \"closed\" })"));
        assertFalse(inline.contains("mode: \"open\""));
        assertTrue(inline.contains("e.isTrusted"));
        assertTrue(inline.contains("window.top !== window"));
        // O script das páginas nunca recebe a senha de uma credencial: quem preenche é o background.
        assertFalse(inline.contains("r.password"), "inline.js não recebe senhas");
        String bg = read("src/background.js");
        assertTrue(bg.contains("sender.frameId !== 0"));
        assertTrue(bg.contains("allFrames: false"));
    }

    @Test
    void textosDaExtensaoTemAsMesmasChavesNosTresIdiomas() throws Exception {
        Set<String> pt = keys("pt_BR");
        assertEquals(pt, keys("en"));
        assertEquals(pt, keys("es"));
        // Toda chave usada nos scripts existe.
        Matcher m = Pattern.compile("[\"](state\\w+|hint\\w+|pair\\w+|unpair\\w+|fill\\w+|retry|appVersion)[\"]").matcher(read("src/popup.js"));
        while (m.find()) {
            assertTrue(pt.contains(m.group(1)), m.group(1));
        }
        // Os textos das sugestões nos campos (t("…") no inline.js e na popup).
        for (String file : new String[]{"src/inline.js", "src/popup.js"}) {
            Matcher g = Pattern.compile("\\bt\\(\"(\\w+)\"").matcher(read(file));
            while (g.find()) {
                assertTrue(pt.contains(g.group(1)), file + ": " + g.group(1));
            }
        }
        // E toda chave que o background e os manifestos pedem.
        for (String file : new String[]{"src/background.js", "src/popup.js"}) {
            Matcher g = Pattern.compile("getMessage\\(\"(\\w+)\"").matcher(read(file));
            while (g.find()) {
                assertTrue(pt.contains(g.group(1)), file + ": " + g.group(1));
            }
        }
        for (String file : new String[]{"manifest.chromium.json", "manifest.firefox.json"}) {
            Matcher g = Pattern.compile("__MSG_(\\w+)__").matcher(read(file));
            while (g.find()) {
                assertTrue(pt.contains(g.group(1)), file + ": " + g.group(1));
            }
        }
    }

    private static Set<String> keys(String locale) throws Exception {
        String json = read("src/_locales/" + locale + "/messages.json");
        Set<String> out = new TreeSet<>();
        Matcher m = Pattern.compile("(?m)^  \"([A-Za-z0-9_]+)\"\\s*:").matcher(json);
        while (m.find()) {
            out.add(m.group(1));
        }
        assertFalse(out.isEmpty());
        return out;
    }
}
