package com.revolkov.vault.service;

import com.revolkov.vault.model.PasswordEntry;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Junta as credenciais de outro cofre (do computador por QR, ou do celular
 * por arquivo) às deste. Regra combinada: SÓ ADICIONA. Nada daqui é apagado
 * nem substituído.
 * <ul>
 *   <li>item que não existe aqui: entra;</li>
 *   <li>mesmo item, mesmo conteúdo: nada muda;</li>
 *   <li>mesmo item com conteúdo diferente (editado de um lado ou dos dois):
 *       ficam OS DOIS. O que chega entra como uma cópia ao lado, com o nome
 *       seguido de {@code copySuffix} (ex.: "GitHub (do computador)").</li>
 * </ul>
 * A cópia tem um identificador derivado do item e da data da edição que
 * chegou: repetir a mesma junção não cria cópias de novo.
 */
public final class VaultMerge {

    private VaultMerge() {
    }

    /** added: itens novos; keptBoth: conflitos que viraram cópia ao lado; unchanged: já estavam iguais. */
    public record Result(List<PasswordEntry> entries, int added, int keptBoth, int unchanged) {
    }

    public static Result merge(List<PasswordEntry> mine, List<PasswordEntry> incoming, String copySuffix) {
        Map<String, PasswordEntry> byId = new LinkedHashMap<>();
        List<PasswordEntry> withoutId = new ArrayList<>();
        for (PasswordEntry e : mine) {
            if (e.getId() == null) {
                withoutId.add(e);
            } else {
                byId.put(e.getId(), e);
            }
        }
        int added = 0;
        int keptBoth = 0;
        int unchanged = 0;
        for (PasswordEntry in : incoming) {
            if (in.isTrashed()) {
                continue;
            }
            if (in.getId() == null) {
                // Formato antigo, sem identificador: só compara o conteúdo.
                boolean present = byId.values().stream().anyMatch(e -> sameContent(e, in))
                        || withoutId.stream().anyMatch(e -> sameContent(e, in));
                if (present) {
                    unchanged++;
                } else {
                    withoutId.add(in);
                    added++;
                }
                continue;
            }
            PasswordEntry current = byId.get(in.getId());
            if (current == null) {
                byId.put(in.getId(), in);
                added++;
            } else if (sameContent(current, in)) {
                unchanged++;
            } else {
                String copyId = copyId(in);
                if (byId.containsKey(copyId)) {
                    unchanged++; // esta mesma versão já entrou como cópia numa junção anterior
                } else {
                    String name = in.getService() + " " + copySuffix;
                    byId.put(copyId, in.asSideBySideCopy(copyId, name.strip()));
                    keptBoth++;
                }
            }
        }
        List<PasswordEntry> out = new ArrayList<>(byId.values());
        out.addAll(withoutId);
        return new Result(out, added, keptBoth, unchanged);
    }

    /**
     * Mesmo conteúdo que importa (o que se vê e se usa). Favorita, etiquetas
     * e histórico ficam de fora: diferença só neles não justifica uma cópia.
     */
    static boolean sameContent(PasswordEntry a, PasswordEntry b) {
        return Objects.equals(a.getType(), b.getType())
                && Objects.equals(a.getService(), b.getService())
                && Objects.equals(a.getAccount(), b.getAccount())
                && Objects.equals(a.getPassword(), b.getPassword())
                && Objects.equals(a.getUrl(), b.getUrl())
                && Objects.equals(a.getNotes(), b.getNotes())
                && Objects.equals(a.getTotp(), b.getTotp())
                && Objects.equals(a.getFields(), b.getFields());
    }

    private static String copyId(PasswordEntry in) {
        return UUID.nameUUIDFromBytes(("merge-copy:" + in.getId() + ":" + in.getUpdatedAt())
                .getBytes(StandardCharsets.UTF_8)).toString();
    }
}
