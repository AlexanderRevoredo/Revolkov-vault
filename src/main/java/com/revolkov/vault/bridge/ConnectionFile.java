package com.revolkov.vault.bridge;

import com.revolkov.vault.model.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * O arquivo "bridge.json" na pasta do cofre: em que porta (127.0.0.1) o app
 * está escutando e o SEGREDO que o relé precisa apresentar. Um segredo novo
 * a cada vez que a integração liga.
 *
 * É ele que separa o "dono" dos outros: a porta local qualquer programa do
 * computador alcança, mas o arquivo é criado JÁ com permissão só do usuário
 * dono (ACL no Windows, 600 no Linux/Mac). Outro usuário do Windows não lê
 * o segredo, e sem ele o app recusa a conexão.
 *
 * Por que não um socket Unix: no Windows o arquivo do socket não aceita
 * permissão própria, não pode ser apagado pelas APIs comuns e, sobrando de
 * uma queda, impede o app de abrir de novo.
 */
public final class ConnectionFile {

    private ConnectionFile() {
    }

    public record Info(int port, String token) {
    }

    /** Grava (substituindo) o arquivo, nascendo só com permissão do dono. */
    public static void write(Path file, int port, String token) throws IOException {
        Files.createDirectories(file.getParent());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("v", (long) BridgeConfig.PROTOCOL_VERSION);
        m.put("port", (long) port);
        m.put("token", token);
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.deleteIfExists(tmp);
        Files.createFile(tmp, ownerOnly(file.getParent()));
        try {
            Files.writeString(tmp, Json.object(m), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Lê o arquivo; vazio se não existe ou está estragado (= app fechado). */
    public static Optional<Info> read(Path file) {
        try {
            if (Files.size(file) > 4096) {
                return Optional.empty();
            }
            Map<String, Object> m = Json.parseObject(Files.readString(file, StandardCharsets.UTF_8));
            if (m.get("port") instanceof Long port && port > 0 && port < 65536
                    && m.get("token") instanceof String token && !token.isEmpty()) {
                return Optional.of(new Info(port.intValue(), token));
            }
            return Optional.empty();
        } catch (IOException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** Atributo de criação "só o dono lê e escreve", conforme o sistema. */
    static FileAttribute<?> ownerOnly(Path dir) throws IOException {
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("acl")) {
            UserPrincipal owner;
            try {
                owner = dir.getFileSystem().getUserPrincipalLookupService()
                        .lookupPrincipalByName(System.getProperty("user.name"));
            } catch (IOException e) {
                owner = Files.getOwner(dir); // conta que o sistema não acha pelo nome
            }
            AclEntry entry = AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(owner)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                    .build();
            List<AclEntry> acl = List.of(entry);
            return new FileAttribute<List<AclEntry>>() {
                @Override public String name() {
                    return "acl:acl";
                }
                @Override public List<AclEntry> value() {
                    return acl;
                }
            };
        }
        return PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
    }
}
