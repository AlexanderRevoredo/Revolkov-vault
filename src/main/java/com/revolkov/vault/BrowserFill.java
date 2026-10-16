package com.revolkov.vault;

import com.revolkov.vault.bridge.BridgeServer;
import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.service.AppLog;
import com.revolkov.vault.service.SiteMatcher;
import javafx.application.Platform;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Busca e preenchimento pedidos pela extensão do navegador (dentro da sessão
 * cifrada, ver bridge.BridgeServer). Lê a lista de credenciais do app na
 * thread da tela — é lá que ela muda — e responde à thread da conexão.
 *
 * Só credenciais (não notas seguras), com senha, cujo "Site" vale para a
 * página segundo SiteMatcher. A busca devolve nome e conta; a senha só sai no
 * preenchimento, e o app confere de novo se a credencial vale para a página.
 */
final class BrowserFill {

    private static final int MAX_TEXT = 200;
    private final AppContext app;

    BrowserFill(AppContext app) {
        this.app = app;
    }

    List<BridgeServer.LoginSummary> find(String pageUrl) {
        return onFxThread(() -> {
            if (app.storage() == null) {
                return List.<BridgeServer.LoginSummary>of();
            }
            return app.entries().stream()
                    .filter(e -> fillable(e, pageUrl))
                    .sorted(Comparator.comparing((PasswordEntry e) -> e.getService().toLowerCase(Locale.ROOT))
                            .thenComparing(e -> e.getAccount().toLowerCase(Locale.ROOT)))
                    .map(e -> new BridgeServer.LoginSummary(e.getId(), cut(e.getService()), cut(e.getAccount())))
                    .toList();
        }, List.of());
    }

    Optional<BridgeServer.LoginSecret> fill(String id, String pageUrl) {
        return onFxThread(() -> {
            if (app.storage() == null) {
                return Optional.<BridgeServer.LoginSecret>empty();
            }
            Optional<PasswordEntry> entry = app.entries().stream()
                    .filter(e -> e.getId().equals(id) && fillable(e, pageUrl))
                    .findFirst();
            entry.ifPresent(e -> {
                String host = SiteMatcher.pageHost(pageUrl).orElse("");
                app.status(app.text("bridge.fill.sent", e.getService(), host), true);
            });
            return entry.map(e -> new BridgeServer.LoginSecret(e.getAccount(), e.getPassword()));
        }, Optional.empty());
    }

    private static boolean fillable(PasswordEntry e, String pageUrl) {
        return !e.isNote() && !e.getPassword().isEmpty() && SiteMatcher.matches(e.getUrl(), pageUrl);
    }

    private static String cut(String s) {
        return s.length() > MAX_TEXT ? s.substring(0, MAX_TEXT) : s;
    }

    /** Roda na thread da tela e espera até 5 s; travou ou falhou = {@code fallback}. */
    private static <T> T onFxThread(Supplier<T> work, T fallback) {
        if (Platform.isFxApplicationThread()) {
            return work.get();
        }
        CompletableFuture<T> f = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                f.complete(work.get());
            } catch (RuntimeException e) {
                f.completeExceptionally(e);
            }
        });
        try {
            return f.get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            AppLog.fine("pedido da extensão não foi atendido a tempo", e);
            return fallback;
        }
    }
}
