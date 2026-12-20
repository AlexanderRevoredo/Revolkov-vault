package com.revolkov.vault.service;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Abre uma pasta ou um site no programa padrão do sistema.
 *
 * No Linux NÃO usa java.awt.Desktop: ele chama o GTK por baixo, o JavaFX
 * também, e Desktop.open() na thread do JavaFX trava o app para sempre. O
 * xdg-open é o comando padrão dos ambientes Linux e roda em outro processo.
 */
public final class SystemOpener {

    private static final boolean LINUX = System.getProperty("os.name", "").startsWith("Linux");
    private static final Path XDG_OPEN = Path.of("/usr/bin/xdg-open");

    private SystemOpener() {
    }

    public static boolean canOpenFolder() {
        return LINUX ? Files.isExecutable(XDG_OPEN) : desktopSupports(Desktop.Action.OPEN);
    }

    public static void openFolder(Path folder) throws IOException {
        if (LINUX) {
            if (!Files.isDirectory(folder)) {
                throw new IOException("a pasta não existe");
            }
            xdgOpen(folder.toAbsolutePath().toString());
        } else {
            Desktop.getDesktop().open(folder.toFile());
        }
    }

    /** {@code uri} já validado por {@link SiteUrl#browsable}. */
    public static void browse(URI uri) throws IOException {
        if (LINUX) {
            xdgOpen(uri.toString());
        } else if (desktopSupports(Desktop.Action.BROWSE)) {
            Desktop.getDesktop().browse(uri);
        }
    }

    private static boolean desktopSupports(Desktop.Action action) {
        return Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(action);
    }

    /** Sem shell e com o alvo como argumento único; não espera o programa aberto terminar. */
    private static void xdgOpen(String target) throws IOException {
        new ProcessBuilder(List.of(XDG_OPEN.toString(), target))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
                .onExit().thenAccept(p -> {
                    if (p.exitValue() != 0) {
                        AppLog.plain("xdg-open terminou com o código " + p.exitValue());
                    }
                });
    }
}
