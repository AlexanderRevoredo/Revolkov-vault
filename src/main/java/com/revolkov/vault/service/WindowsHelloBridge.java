package com.revolkov.vault.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;

/**
 * Ponte real com o Windows Hello: roda o auxiliar revolkov-hello.exe (C#, ver
 * native/windows-hello), que usa a API KeyCredentialManager do Windows.
 *
 * Protocolo: um comando por execução; o desafio vai pela entrada padrão (em
 * Base64) e a resposta volta numa linha: "OK ..." ou "ERR motivo". A
 * assinatura nunca vai em argumento de linha de comando (lá ela ficaria
 * visível para outros programas da mesma sessão).
 *
 * Onde fica o auxiliar: a propriedade "vault.helloHelper" (testes e
 * desenvolvimento), ou ao lado dos .jar do app instalado (o instalador o
 * copia para lá). Sem o auxiliar, available() devolve false e o recurso
 * simplesmente não aparece.
 */
public final class WindowsHelloBridge implements HelloUnlock.Bridge {

    static final String HELPER_NAME = "revolkov-hello.exe";
    private Boolean availableCache;

    /** O auxiliar, se existir nesta instalação. */
    static Path helper() {
        String override = System.getProperty("vault.helloHelper");
        if (override != null && !override.isBlank()) {
            Path p = Path.of(override);
            return Files.isRegularFile(p) ? p : null;
        }
        if (!System.getProperty("os.name", "").startsWith("Windows")) {
            return null;
        }
        try {
            Path codeSource = Path.of(WindowsHelloBridge.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path dir = Files.isDirectory(codeSource) ? codeSource : codeSource.getParent();
            for (Path candidate : List.of(dir.resolve(HELPER_NAME),
                    dir.resolveSibling("hello").resolve(HELPER_NAME))) { // target/hello (desenvolvimento)
                if (Files.isRegularFile(candidate)) {
                    return candidate;
                }
            }
        } catch (Exception e) {
            AppLog.plain("não foi possível localizar o auxiliar do Windows Hello", e);
        }
        return null;
    }

    @Override
    public synchronized boolean available() {
        if (availableCache == null) {
            try {
                availableCache = helper() != null && "OK yes".equals(run("available", null, null));
            } catch (HelloUnlock.HelloException e) {
                availableCache = false;
            }
        }
        return availableCache;
    }

    @Override
    public byte[] createAndSign(String name, byte[] challenge) throws HelloUnlock.HelloException {
        return signature(run("create", name, challenge));
    }

    @Override
    public byte[] sign(String name, byte[] challenge) throws HelloUnlock.HelloException {
        return signature(run("sign", name, challenge));
    }

    @Override
    public void remove(String name) {
        try {
            run("remove", name, null);
        } catch (HelloUnlock.HelloException e) {
            AppLog.plain("chave do Windows Hello não removida (" + e.reason() + ")");
        }
    }

    private static byte[] signature(String reply) throws HelloUnlock.HelloException {
        if (reply.startsWith("OK ")) {
            try {
                return Base64.getDecoder().decode(reply.substring(3).trim());
            } catch (IllegalArgumentException e) {
                throw new HelloUnlock.HelloException(HelloUnlock.HelloException.Reason.FAILED, "resposta inválida");
            }
        }
        throw new HelloUnlock.HelloException(HelloUnlock.HelloException.Reason.FAILED, "resposta inesperada");
    }

    /** Roda um comando do auxiliar e devolve a linha "OK ..." (ERR vira exceção). */
    private static String run(String command, String name, byte[] stdin) throws HelloUnlock.HelloException {
        Path exe = helper();
        if (exe == null) {
            throw new HelloUnlock.HelloException(HelloUnlock.HelloException.Reason.UNAVAILABLE, "auxiliar ausente");
        }
        ProcessBuilder pb = name == null
                ? new ProcessBuilder(exe.toString(), command)
                : new ProcessBuilder(exe.toString(), command, name);
        pb.redirectErrorStream(true);
        try {
            Process p = pb.start();
            try (Writer w = new OutputStreamWriter(p.getOutputStream(), StandardCharsets.US_ASCII)) {
                if (stdin != null) {
                    w.write(Base64.getEncoder().encodeToString(stdin));
                    w.write('\n');
                }
            }
            String line;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.US_ASCII))) {
                line = r.readLine();
            }
            p.waitFor();
            if (line == null) {
                throw new HelloUnlock.HelloException(HelloUnlock.HelloException.Reason.FAILED, "sem resposta");
            }
            if (line.startsWith("OK")) {
                return line;
            }
            String why = line.startsWith("ERR ") ? line.substring(4).trim() : line;
            throw new HelloUnlock.HelloException(reasonOf(why), why);
        } catch (IOException e) {
            throw new HelloUnlock.HelloException(HelloUnlock.HelloException.Reason.FAILED, String.valueOf(e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new HelloUnlock.HelloException(HelloUnlock.HelloException.Reason.FAILED, "interrompido");
        }
    }

    private static HelloUnlock.HelloException.Reason reasonOf(String status) {
        return switch (status) {
            case "UserCanceled" -> HelloUnlock.HelloException.Reason.CANCELED;
            case "NotFound" -> HelloUnlock.HelloException.Reason.NOT_FOUND;
            case "SecurityDeviceLocked" -> HelloUnlock.HelloException.Reason.LOCKED;
            case "UserPrefersPassword" -> HelloUnlock.HelloException.Reason.CANCELED;
            default -> HelloUnlock.HelloException.Reason.FAILED;
        };
    }
}
