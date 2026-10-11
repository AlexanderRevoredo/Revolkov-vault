package com.revolkov.vault.service;

import com.revolkov.vault.model.CustomField;
import com.revolkov.vault.model.PasswordEntry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Importa credenciais de um CSV exportado por outro gerenciador de senhas.
 *
 * O trabalho é todo de MAPEAMENTO: cada gerenciador nomeia as colunas de um
 * jeito ({@code login_password} no Bitwarden, {@code Password} no KeePassXC,
 * {@code password} no LastPass...). Um {@link Preset} sabe os nomes de coluna
 * prováveis para cada campo do REVOLKOV VAULT; {@link #detect} escolhe o
 * preset pela linha de cabeçalho e {@link #autoMap} monta o mapa coluna→campo,
 * que a interface deixa o usuário ajustar antes de confirmar.
 *
 * TOTP e pasta não têm campo próprio no cofre: viram texto nas notas.
 */
public final class VaultImporter {

    /** Campos do REVOLKOV VAULT que um CSV pode alimentar. */
    public enum Field { SERVICE, ACCOUNT, PASSWORD, URL, NOTES, TOTP, FOLDER, FIELDS, TYPE }

    /**
     * Um formato de origem conhecido. {@code aliases} liga cada campo a nomes
     * de coluna possíveis (comparados sem diferenciar maiúsculas/espaços).
     */
    public record Preset(String id, String displayName, Map<Field, List<String>> aliases) {
        /** Fração dos campos deste preset que acharam coluna no cabeçalho (0..1). */
        double score(List<String> normHeaders) {
            int hit = 0;
            for (List<String> names : aliases.values()) {
                for (String name : names) {
                    if (normHeaders.contains(norm(name))) {
                        hit++;
                        break;
                    }
                }
            }
            return aliases.isEmpty() ? 0 : (double) hit / aliases.size();
        }

        boolean hasPasswordColumn(List<String> normHeaders) {
            return aliases.getOrDefault(Field.PASSWORD, List.of()).stream()
                    .anyMatch(a -> normHeaders.contains(norm(a)));
        }
    }

    /** Resultado de {@link #build}: as entradas + o que foi descartado. */
    public record Result(List<PasswordEntry> entries, int totalRows, int skippedNoPassword) {
    }

    private static final List<Preset> PRESETS = List.of(
            new Preset("bitwarden", "Bitwarden", Map.of(
                    Field.SERVICE, List.of("name"),
                    Field.ACCOUNT, List.of("login_username"),
                    Field.PASSWORD, List.of("login_password"),
                    Field.URL, List.of("login_uri"),
                    Field.NOTES, List.of("notes"),
                    Field.TOTP, List.of("login_totp"),
                    Field.FOLDER, List.of("folder"),
                    Field.FIELDS, List.of("fields"),
                    Field.TYPE, List.of("type"))),
            new Preset("keepassxc", "KeePassXC", Map.of(
                    Field.SERVICE, List.of("Title"),
                    Field.ACCOUNT, List.of("Username"),
                    Field.PASSWORD, List.of("Password"),
                    Field.URL, List.of("URL"),
                    Field.NOTES, List.of("Notes"),
                    Field.TOTP, List.of("TOTP"),
                    Field.FOLDER, List.of("Group"))),
            new Preset("1password", "1Password", Map.of(
                    Field.SERVICE, List.of("Title"),
                    Field.ACCOUNT, List.of("Username"),
                    Field.PASSWORD, List.of("Password"),
                    Field.URL, List.of("Url", "URL", "Website"),
                    Field.NOTES, List.of("Notes"),
                    Field.TOTP, List.of("OTPAuth", "One-time password"))),
            new Preset("lastpass", "LastPass", Map.of(
                    Field.SERVICE, List.of("name"),
                    Field.ACCOUNT, List.of("username"),
                    Field.PASSWORD, List.of("password"),
                    Field.URL, List.of("url"),
                    Field.NOTES, List.of("extra"),
                    Field.TOTP, List.of("totp"),
                    Field.FOLDER, List.of("grouping"))),
            new Preset("protonpass", "Proton Pass", Map.of(
                    Field.SERVICE, List.of("name"),
                    Field.ACCOUNT, List.of("username", "email"),
                    Field.PASSWORD, List.of("password"),
                    Field.URL, List.of("url"),
                    Field.NOTES, List.of("note", "notes"),
                    Field.TOTP, List.of("totp"))),
            new Preset("chrome", "Chrome / Edge", Map.of(
                    Field.SERVICE, List.of("name"),
                    Field.ACCOUNT, List.of("username"),
                    Field.PASSWORD, List.of("password"),
                    Field.URL, List.of("url"),
                    Field.NOTES, List.of("note"))),
            new Preset("firefox", "Firefox", Map.of(
                    // Firefox não exporta um "nome" — o serviço sai do host da URL.
                    Field.ACCOUNT, List.of("username"),
                    Field.PASSWORD, List.of("password"),
                    Field.URL, List.of("url"))));

    private VaultImporter() {
    }

    public static List<Preset> presets() {
        return PRESETS;
    }

    /**
     * Escolhe o preset cuja proporção de campos reconhecidos é maior — e não o
     * primeiro que "encosta". Sem isto, formatos com colunas genéricas
     * (username/password/url) roubariam a detecção do Firefox e do Proton Pass.
     * Abaixo de 75% de campos reconhecidos, devolve null (o usuário mapeia à mão).
     */
    public static Preset detect(List<String> headers) {
        List<String> nh = headers.stream().map(VaultImporter::norm).toList();
        Preset best = null;
        double bestScore = 0;
        for (Preset p : PRESETS) {
            if (!p.hasPasswordColumn(nh)) {
                continue;
            }
            double s = p.score(nh);
            if (s > bestScore) {
                bestScore = s;
                best = p;
            }
        }
        return bestScore >= 0.75 ? best : null;
    }

    /** coluna→campo a partir dos apelidos do preset. Índice -1 = campo sem coluna. */
    public static Map<Field, Integer> autoMap(List<String> headers, Preset preset) {
        Map<Field, Integer> map = new LinkedHashMap<>();
        for (Field f : Field.values()) {
            map.put(f, -1);
        }
        if (preset == null) {
            return map;
        }
        List<String> norm = headers.stream().map(VaultImporter::norm).toList();
        preset.aliases().forEach((field, names) -> {
            for (String name : names) {
                int idx = norm.indexOf(norm(name));
                if (idx >= 0) {
                    map.put(field, idx);
                    return;
                }
            }
        });
        return map;
    }

    /**
     * Constrói as credenciais a partir das linhas de dados (sem o cabeçalho) e
     * do mapeamento coluna→campo.
     *
     * Regras:
     *   - linha sem senha é ignorada (contada em skippedNoPassword);
     *   - a senha não é aparada (espaços nas pontas são preservados);
     *   - serviço vazio vira o host da URL (ou "Importado" se não houver URL);
     *   - conta vazia tenta a 2ª coluna de ACCOUNT do preset (ex.: email);
     *   - TOTP e pasta, quando existem, entram nas notas.
     */
    public static Result build(List<List<String>> dataRows, Map<Field, Integer> mapping,
                               List<String> accountFallbackAliases, List<String> headers) {
        return build(dataRows, mapping, accountFallbackAliases, headers, false);
    }

    /**
     * @param totpField true = um código 2FA válido vai para o campo próprio da
     *                  credencial (recurso ligado); false, ou código que não dá
     *                  para ler, = entra nas notas como "TOTP: ..." (como antes).
     */
    public static Result build(List<List<String>> dataRows, Map<Field, Integer> mapping,
                               List<String> accountFallbackAliases, List<String> headers, boolean totpField) {
        List<PasswordEntry> out = new ArrayList<>();
        int skipped = 0;

        int accFallbackIdx = -1;
        if (accountFallbackAliases != null && mapping.getOrDefault(Field.ACCOUNT, -1) >= 0) {
            List<String> norm = headers.stream().map(VaultImporter::norm).toList();
            for (String a : accountFallbackAliases) {
                int idx = norm.indexOf(norm(a));
                if (idx >= 0 && idx != mapping.get(Field.ACCOUNT)) {
                    accFallbackIdx = idx;
                    break;
                }
            }
        }

        for (List<String> row : dataRows) {
            // A senha entra EXATAMENTE como veio: espaço no começo ou no fim
            // faz parte dela (cortar trocaria a senha sem avisar). Só uma
            // célula vazia ou só com espaços conta como "sem senha".
            String password = rawCell(row, mapping.get(Field.PASSWORD));
            // Nota segura do Bitwarden (type = note): entra como nota, sem senha.
            if ("note".equalsIgnoreCase(cell(row, mapping.get(Field.TYPE)))) {
                String title = cell(row, mapping.get(Field.SERVICE));
                String folderName = cell(row, mapping.get(Field.FOLDER));
                title = title.isEmpty() ? "Nota" : title;
                if (!folderName.isEmpty()) {
                    title = folderName + " / " + title;
                }
                List<String> noteTags = new ArrayList<>();
                List<CustomField> noteFields = parseFieldsCell(rawCell(row, mapping.get(Field.FIELDS)), noteTags);
                out.add(PasswordEntry.note(title.trim(), cell(row, mapping.get(Field.NOTES)))
                        .withTags(noteTags)
                        .withFields(noteFields));
                continue;
            }
            if (password.isBlank()) {
                skipped++;
                continue;
            }
            String service = cell(row, mapping.get(Field.SERVICE));
            String account = cell(row, mapping.get(Field.ACCOUNT));
            String url = cell(row, mapping.get(Field.URL));
            String notes = cell(row, mapping.get(Field.NOTES));
            String totp = cell(row, mapping.get(Field.TOTP));
            String folder = cell(row, mapping.get(Field.FOLDER));

            if (account.isEmpty() && accFallbackIdx >= 0) {
                account = cell(row, accFallbackIdx);
            }
            if (service.isEmpty()) {
                service = hostOf(url);
            }
            if (service.isEmpty()) {
                service = "Importado";
            }
            if (!folder.isEmpty()) {
                service = folder + " / " + service;
            }

            String totpUri = "";
            if (totpField && !totp.isEmpty()) {
                try {
                    totpUri = Totp.parse(totp).toUri();
                    totp = "";
                } catch (Totp.InvalidTotpException ignored) {
                    // não deu para ler: fica nas notas, sem perder nada
                }
            }
            StringBuilder n = new StringBuilder(notes);
            if (!totp.isEmpty()) {
                if (n.length() > 0) {
                    n.append("\n");
                }
                n.append("TOTP: ").append(totp);
            }

            int length = Math.max(4, Math.min(64, password.length()));
            List<String> tags = new ArrayList<>();
            List<CustomField> fields = parseFieldsCell(rawCell(row, mapping.get(Field.FIELDS)), tags);
            out.add(new PasswordEntry(
                    service.trim(), account.trim(), password,
                    url.trim(), n.toString().strip(),
                    true, true, true, true, length)
                    .withTags(tags)
                    .withFields(fields)
                    .withTotp(totpUri));
        }
        return new Result(out, dataRows.size(), skipped);
    }

    // ------------------------------------------------------------------

    /**
     * A coluna "fields" do Bitwarden: um "nome: valor" por linha. A linha
     * "tags: a, b" (que a exportação deste app escreve) vira etiquetas; as
     * outras, campos personalizados. O CSV não diz quais eram ocultos, então
     * todos entram OCULTOS — melhor a pessoa desocultar um número de cliente
     * do que deixar um PIN à mostra.
     */
    static List<CustomField> parseFieldsCell(String cell, List<String> tagsOut) {
        List<CustomField> out = new ArrayList<>();
        if (cell == null || cell.isBlank()) {
            return out;
        }
        for (String line : cell.split("\r?\n")) {
            if (line.isBlank()) {
                continue;
            }
            int sep = line.indexOf(": ");
            int skip = 2;
            if (sep < 0) {
                sep = line.indexOf(':');
                skip = 1;
            }
            String name = sep < 0 ? "" : line.substring(0, sep).strip();
            String value = sep < 0 ? line : line.substring(sep + skip);
            if (name.equalsIgnoreCase(CsvExporter.TAGS_FIELD)) {
                tagsOut.addAll(List.of(value.split(",")));
                continue;
            }
            out.add(new CustomField(name, value, true));
        }
        return out;
    }

    private static String rawCell(List<String> row, Integer idx) {
        if (idx == null || idx < 0 || idx >= row.size()) {
            return "";
        }
        return row.get(idx) == null ? "" : row.get(idx);
    }

    private static String cell(List<String> row, Integer idx) {
        if (idx == null || idx < 0 || idx >= row.size()) {
            return "";
        }
        return row.get(idx) == null ? "" : row.get(idx).trim();
    }

    /** "https://www.github.com/login" -> "github.com". Devolve "" se não parecer URL. */
    static String hostOf(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        String s = url.trim();
        int scheme = s.indexOf("://");
        if (scheme >= 0) {
            s = s.substring(scheme + 3);
        }
        int slash = s.indexOf('/');
        if (slash >= 0) {
            s = s.substring(0, slash);
        }
        int at = s.indexOf('@'); // user:pass@host
        if (at >= 0) {
            s = s.substring(at + 1);
        }
        int colon = s.indexOf(':'); // host:port
        if (colon >= 0) {
            s = s.substring(0, colon);
        }
        if (s.startsWith("www.")) {
            s = s.substring(4);
        }
        return s.contains(".") ? s : "";
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT).replace(" ", "").replace("_", "");
    }
}
