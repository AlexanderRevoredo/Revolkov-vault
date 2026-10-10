package com.revolkov.vault.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Representa UMA credencial salva (uma linha da tabela): o serviço
 * (Netflix, Google...), a conta/e-mail, a senha, e quais opções de geração
 * foram usadas pra criar essa senha (maiúsculas, símbolos, tamanho...).
 *
 * Guardamos essas opções junto com a senha para poder "lembrar" as
 * preferências da última vez que o usuário gerou uma senha pra esse mesmo
 * serviço (ver MainApp.loadPreferencesForService()).
 *
 * Essa classe é basicamente um "molde de dados": só tem construtor e
 * getters, sem nenhuma lógica. Não tem setters de propósito — para "editar"
 * uma credencial, o resto do app cria um PasswordEntry NOVO em vez de mudar
 * um existente (ver MainApp.onSave()).
 */
public class PasswordEntry {

    private String service;
    private String account;
    private String password;
    // Formato v2: URL do site e notas livres (códigos de recuperação, PIN,
    // observações...). Podem ser vazios. Entradas gravadas no formato antigo
    // (v1, 8 campos) carregam com estes dois em branco — ver fromLine().
    private String url;
    private String notes;
    private boolean useUpper;
    private boolean useLower;
    private boolean useNumbers;
    private boolean useSymbols;
    private int length;
    // Formato v3: identidade estável e datas. id == null só em credenciais
    // recém-lidas de um formato antigo (8/10 campos), antes de o cofre
    // regravá-las em v3 — o PasswordStorage faz isso na hora de abrir.
    // Datas em ms; 0 = desconhecida (credenciais de antes do v3).
    private String id;
    private long createdAt;
    private long updatedAt;
    // Campos JSON que esta versão não conhece (de uma versão mais nova do
    // app), guardados crus e regravados iguais — para não perder dados.
    private Map<String, String> unknownJson = Map.of();

    /** Construtor canônico (v2): com URL e notas. */
    public PasswordEntry(String service, String account, String password,
                          String url, String notes,
                          boolean useUpper, boolean useLower, boolean useNumbers, boolean useSymbols,
                          int length) {
        this.service = service;
        this.account = account;
        this.password = password;
        this.url = url == null ? "" : url;
        this.notes = notes == null ? "" : notes;
        this.useUpper = useUpper;
        this.useLower = useLower;
        this.useNumbers = useNumbers;
        this.useSymbols = useSymbols;
        this.length = length;
    }

    /** Compat: entradas sem URL nem notas (formato v1). */
    public PasswordEntry(String service, String account, String password,
                          boolean useUpper, boolean useLower, boolean useNumbers, boolean useSymbols,
                          int length) {
        this(service, account, password, "", "", useUpper, useLower, useNumbers, useSymbols, length);
    }

    public String getService() {
        return service;
    }

    public String getAccount() {
        return account;
    }

    public String getPassword() {
        return password;
    }

    public String getUrl() {
        return url;
    }

    public String getNotes() {
        return notes;
    }

    public boolean isUseUpper() {
        return useUpper;
    }

    public boolean isUseLower() {
        return useLower;
    }

    public boolean isUseNumbers() {
        return useNumbers;
    }

    public boolean isUseSymbols() {
        return useSymbols;
    }

    public int getLength() {
        return length;
    }

    /** Identificador estável (UUID); null só antes de o cofre migrar para v3. */
    public String getId() {
        return id;
    }

    /** Quando a credencial foi criada (ms); 0 = desconhecido (anterior ao v3). */
    public long getCreatedAt() {
        return createdAt;
    }

    /** Última alteração (ms); 0 = desconhecido (anterior ao v3). */
    public long getUpdatedAt() {
        return updatedAt;
    }

    // ------------------------------------------------------------------
    // Identidade e datas (formato v3)
    // ------------------------------------------------------------------

    private PasswordEntry copy() {
        PasswordEntry e = new PasswordEntry(service, account, password, url, notes,
                useUpper, useLower, useNumbers, useSymbols, length);
        e.id = id;
        e.createdAt = createdAt;
        e.updatedAt = updatedAt;
        e.unknownJson = unknownJson;
        return e;
    }

    /** Esta credencial como NOVA: identificador novo, criada e alterada agora. */
    public PasswordEntry asNew(long now) {
        PasswordEntry e = copy();
        e.id = UUID.randomUUID().toString();
        e.createdAt = now;
        e.updatedAt = now;
        e.unknownJson = Map.of();
        return e;
    }

    /**
     * Esta credencial como EDIÇÃO de {@code previous}: mantém o identificador,
     * a data de criação e os campos desconhecidos dela; alterada agora.
     */
    public PasswordEntry editedFrom(PasswordEntry previous, long now) {
        PasswordEntry e = copy();
        e.id = previous.id != null ? previous.id : UUID.randomUUID().toString();
        e.createdAt = previous.createdAt;
        e.updatedAt = now;
        e.unknownJson = previous.unknownJson;
        return e;
    }

    /**
     * Credencial ainda sem identificador (lida de uma linha de formato antigo):
     * ganha um identificador DETERMINÍSTICO, calculado do próprio conteúdo da
     * linha e da sua ocorrência (1ª, 2ª... linha idêntica). Assim abrir o cofre
     * não precisa gravar nada, e o identificador é o mesmo em toda abertura
     * — até o primeiro salvamento, que o grava de vez em v3. Datas ficam 0
     * (desconhecidas).
     */
    public PasswordEntry withStableIdFrom(String legacyLine, int occurrence) {
        if (id != null) {
            return this;
        }
        PasswordEntry e = copy();
        e.id = UUID.nameUUIDFromBytes((legacyLine + "\u0000" + occurrence)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        return e;
    }

    // ------------------------------------------------------------------
    // Formato v3: uma linha JSON por credencial
    // ------------------------------------------------------------------

    /** Nomes que este formato conhece; qualquer outro é preservado cru. */
    private static final Set<String> KNOWN = Set.of("v", "id", "service", "account", "password", "url", "notes",
            "upper", "lower", "numbers", "symbols", "length", "created", "updated");

    /** true se a linha do cofre está no formato v3 (JSON). Linhas antigas começam com texto. */
    public static boolean isJsonLine(String line) {
        return line.startsWith("{");
    }

    /**
     * A credencial como UMA linha JSON (sem quebras de linha). Precisa ter id
     * — quem grava (PasswordStorage) garante isso.
     */
    public String toJsonLine() {
        if (id == null) {
            throw new IllegalStateException("credencial sem identificador não pode ser gravada em v3");
        }
        StringBuilder sb = new StringBuilder(160).append("{\"v\":3");
        field(sb, "id", EntryJson.quote(id));
        field(sb, "service", EntryJson.quote(service));
        field(sb, "account", EntryJson.quote(account));
        field(sb, "password", EntryJson.quote(password));
        field(sb, "url", EntryJson.quote(url));
        field(sb, "notes", EntryJson.quote(notes));
        field(sb, "upper", String.valueOf(useUpper));
        field(sb, "lower", String.valueOf(useLower));
        field(sb, "numbers", String.valueOf(useNumbers));
        field(sb, "symbols", String.valueOf(useSymbols));
        field(sb, "length", String.valueOf(length));
        field(sb, "created", String.valueOf(createdAt));
        field(sb, "updated", String.valueOf(updatedAt));
        unknownJson.forEach((k, raw) -> field(sb, k, raw));
        return sb.append('}').toString();
    }

    private static void field(StringBuilder sb, String key, String jsonValue) {
        sb.append(',').append(EntryJson.quote(key)).append(':').append(jsonValue);
    }

    /** O caminho inverso de toJsonLine(). Linha inválida = IllegalArgumentException. */
    public static PasswordEntry fromJsonLine(String line) {
        Map<String, Object> m = EntryJson.parseObject(line);
        Object version = m.get("v");
        if (!(version instanceof Long v) || v != 3) {
            throw new IllegalArgumentException("Linha do cofre de versão desconhecida: " + version);
        }
        PasswordEntry e = new PasswordEntry(text(m, "service"), text(m, "account"), text(m, "password"),
                text(m, "url"), text(m, "notes"),
                flag(m, "upper"), flag(m, "lower"), flag(m, "numbers"), flag(m, "symbols"),
                (int) number(m, "length"));
        e.id = text(m, "id");
        if (e.id.isBlank()) {
            throw new IllegalArgumentException("Credencial sem identificador");
        }
        e.createdAt = number(m, "created");
        e.updatedAt = number(m, "updated");
        Map<String, String> unknown = new LinkedHashMap<>();
        m.forEach((k, val) -> {
            if (!KNOWN.contains(k)) {
                unknown.put(k, rawJson(val));
            }
        });
        e.unknownJson = unknown.isEmpty() ? Map.of() : Collections.unmodifiableMap(unknown);
        return e;
    }

    private static String text(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v == null) {
            return "";
        }
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException("Campo " + key + " deveria ser texto");
        }
        return s;
    }

    private static boolean flag(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (!(v instanceof Boolean b)) {
            throw new IllegalArgumentException("Campo " + key + " deveria ser true/false");
        }
        return b;
    }

    private static long number(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v == null) {
            return 0;
        }
        if (!(v instanceof Long n)) {
            throw new IllegalArgumentException("Campo " + key + " deveria ser número");
        }
        return n;
    }

    private static String rawJson(Object v) {
        if (v == null) {
            return "null";
        }
        if (v instanceof EntryJson.Raw raw) {
            return raw.json();
        }
        if (v instanceof String s) {
            return EntryJson.quote(s);
        }
        return String.valueOf(v); // Long ou Boolean
    }

    /**
     * Converte essa credencial em UMA linha de texto, pronta para gravar no
     * cofre. Os campos ficam separados por "|", na ordem:
     * serviço|conta|senha|maiúsculas|minúsculas|números|símbolos|tamanho|url|notas
     *
     * Os campos 9 e 10 (url, notas) foram adicionados no "formato v2". Como
     * eles ficam NO FIM da linha, um cofre antigo (8 campos) continua sendo
     * lido sem migração: fromLine() só assume url/notas vazios quando faltam.
     * A primeira gravação depois de atualizar já passa a linha para 10 campos.
     *
     * Escape (ver escape() abaixo): se a senha ou uma nota contiver "|", "\"
     * ou quebra de linha, esses caracteres são protegidos para não serem
     * confundidos com o separador de campos ou o fim da linha.
     */
    public String toLine() {
        return String.join("|",
                escape(service),
                escape(account),
                escape(password),
                String.valueOf(useUpper),
                String.valueOf(useLower),
                String.valueOf(useNumbers),
                String.valueOf(useSymbols),
                String.valueOf(length),
                escape(url),
                escape(notes));
    }

    /**
     * Faz o caminho inverso de toLine(): recebe uma linha do arquivo e
     * reconstrói o objeto PasswordEntry a partir dela.
     *
     * Aceita tanto linhas v1 (8 campos) quanto v2 (10 campos): a contagem de
     * campos É o "número de versão". Faltando url/notas, entram vazios.
     */
    public static PasswordEntry fromLine(String line) {
        List<String> parts = splitEscaped(line);
        if (parts.size() < 8) {
            throw new IllegalArgumentException("Linha do cofre em formato inválido: " + parts.size() + " campos");
        }
        String url = parts.size() > 8 ? parts.get(8) : "";
        String notes = parts.size() > 9 ? parts.get(9) : "";
        return new PasswordEntry(
                parts.get(0),
                parts.get(1),
                parts.get(2),
                url,
                notes,
                Boolean.parseBoolean(parts.get(3)),
                Boolean.parseBoolean(parts.get(4)),
                Boolean.parseBoolean(parts.get(5)),
                Boolean.parseBoolean(parts.get(6)),
                Integer.parseInt(parts.get(7)));
    }

    /**
     * "Protege" os caracteres que teriam significado especial no arquivo:
     *
     *   \  vira  \\   (a própria barra precisa ser protegida primeiro,
     *                  senão bagunçaria as substituições seguintes)
     *   |  vira  \|   (para não ser lido como separador de campos)
     *   quebra de linha vira \n  (para a credencial não virar duas linhas)
     */
    private static String escape(String value) {
        return value
                .replace("\\", "\\\\")
                .replace("|", "\\|")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
    }

    /**
     * Separa a linha nos "|" que são REALMENTE separadores, ignorando os que
     * foram protegidos por escape(), e já desfaz a proteção de cada caractere.
     *
     * Não dá para usar split() aqui porque ele não entende escape — por isso
     * percorremos a linha caractere por caractere:
     *
     * - se o caractere anterior foi uma barra invertida, este caractere é
     *   conteúdo literal (ou um código como "n" = quebra de linha);
     * - se for uma barra invertida, ligamos a "flag" de escape e seguimos;
     * - se for um "|" solto, terminamos o campo atual e começamos o próximo;
     * - qualquer outro caractere é acrescentado ao campo atual.
     */
    private static List<String> splitEscaped(String line) {
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean escaping = false;

        for (char c : line.toCharArray()) {
            if (escaping) {
                switch (c) {
                    case 'n' -> current.append('\n');
                    case 'r' -> current.append('\r');
                    default -> current.append(c); // cobre \\ e \|
                }
                escaping = false;
            } else if (c == '\\') {
                escaping = true;
            } else if (c == '|') {
                parts.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        parts.add(current.toString()); // o último campo não é seguido de "|"
        return parts;
    }

    @Override
    public String toString() {
        return service + " (" + account + ")";
    }
}
