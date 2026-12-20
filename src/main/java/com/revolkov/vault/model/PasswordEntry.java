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
    // Senhas anteriores, da mais recente para a mais antiga (no máximo
    // HISTORY_LIMIT). Só a edição que TROCA a senha acrescenta um item.
    private List<PasswordHistoryItem> history = List.of();

    /** Quantas senhas anteriores cada credencial guarda. */
    public static final int HISTORY_LIMIT = 10;
    // Lixeira: quando a credencial foi movida para lá (ms); 0 = ativa.
    private long deletedAt;

    // Organização: favorita e etiquetas (já normalizadas — ver normalizeTags).
    private boolean favorite;
    private List<String> tags = List.of();

    // Tipo do registro: "login" (credencial, o padrão) ou "note" (nota segura:
    // só título, texto, etiquetas e campos — sem conta nem senha). Um tipo que
    // esta versão não conhece (de uma versão futura) é guardado e regravado
    // igual, e o registro aparece como credencial.
    private String type = TYPE_LOGIN;
    public static final String TYPE_LOGIN = "login";
    public static final String TYPE_NOTE = "note";

    // Código 2FA (TOTP): o link otpauth:// canônico (ver service.Totp); "" = sem.
    private String totp = "";

    // Campos personalizados, na ordem em que foram criados (ver normalizeFields).
    private List<CustomField> fields = List.of();

    /** Limites dos campos personalizados. */
    public static final int MAX_FIELDS = 30;
    public static final int MAX_FIELD_NAME = 64;
    public static final int MAX_FIELD_VALUE = 2000;

    /** Limites das etiquetas: quantas por credencial e o tamanho de cada uma. */
    public static final int MAX_TAGS = 20;
    public static final int MAX_TAG_LENGTH = 32;

    /** Quanto tempo uma credencial fica na lixeira antes de sair de vez. */
    public static final long TRASH_RETENTION_MS = 30L * 24 * 60 * 60 * 1000;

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

    /** Senhas anteriores, da mais recente para a mais antiga (lista imutável). */
    public List<PasswordHistoryItem> getHistory() {
        return history;
    }

    public boolean isFavorite() {
        return favorite;
    }

    /** Etiquetas na ordem em que foram escritas (lista imutável, sem repetidas). */
    public List<String> getTags() {
        return tags;
    }

    /** "login", "note" ou um tipo de versão futura (tratado como credencial). */
    public String getType() {
        return type;
    }

    /** true para nota segura: sem conta nem senha, fora das verificações de senha. */
    public boolean isNote() {
        return TYPE_NOTE.equals(type);
    }

    /**
     * Uma nota segura nova (ainda sem identificador — use asNew): título e
     * texto; conta, senha e site vazios.
     */
    public static PasswordEntry note(String title, String text) {
        PasswordEntry e = new PasswordEntry(title, "", "", "", text, true, true, true, true, 16);
        e.type = TYPE_NOTE;
        return e;
    }

    /** Link otpauth:// do código 2FA; "" se a credencial não tem. */
    public String getTotp() {
        return totp;
    }

    public boolean hasTotp() {
        return !totp.isEmpty();
    }

    /** Esta credencial com este código 2FA (o link canônico; "" remove). */
    public PasswordEntry withTotp(String otpauthUri) {
        PasswordEntry e = copy();
        e.totp = otpauthUri == null ? "" : otpauthUri.strip();
        return e;
    }

    /** Campos personalizados (lista imutável). */
    public List<CustomField> getFields() {
        return fields;
    }

    /** Esta credencial com estes campos personalizados (normalizados). */
    public PasswordEntry withFields(java.util.Collection<CustomField> value) {
        PasswordEntry e = copy();
        e.fields = normalizeFields(value);
        return e;
    }

    /**
     * Campos limpos: linha totalmente vazia (sem nome e sem valor) sai; nome
     * sem espaços nas pontas (vazio vira "Campo"); quebras de linha viram
     * espaço (nome e valor); o VALOR não é aparado — como a senha, espaço
     * pode fazer parte dele. Tamanhos e quantidade limitados.
     */
    public static List<CustomField> normalizeFields(java.util.Collection<CustomField> raw) {
        List<CustomField> out = new ArrayList<>();
        for (CustomField f : raw) {
            if (f == null || out.size() >= MAX_FIELDS) {
                continue;
            }
            String name = oneLine(f.name()).strip();
            String value = oneLine(f.value());
            if (name.isEmpty() && value.isBlank()) {
                continue;
            }
            if (name.isEmpty()) {
                name = "Campo";
            }
            out.add(new CustomField(cut(name, MAX_FIELD_NAME), cut(value, MAX_FIELD_VALUE), f.hidden()));
        }
        return List.copyOf(out);
    }

    private static String oneLine(String s) {
        return s.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ');
    }

    private static String cut(String s, int maxCodePoints) {
        return s.codePointCount(0, s.length()) <= maxCodePoints ? s
                : s.substring(0, s.offsetByCodePoints(0, maxCodePoints));
    }

    /** Esta credencial marcada (ou não) como favorita. Datas não mudam: é organização. */
    public PasswordEntry withFavorite(boolean value) {
        PasswordEntry e = copy();
        e.favorite = value;
        return e;
    }

    /** Esta credencial com estas etiquetas (normalizadas). */
    public PasswordEntry withTags(java.util.Collection<String> value) {
        PasswordEntry e = copy();
        e.tags = normalizeTags(value);
        return e;
    }

    /** true se tem a etiqueta, sem diferenciar maiúsculas/minúsculas. */
    public boolean hasTag(String tag) {
        return tags.stream().anyMatch(t -> t.equalsIgnoreCase(tag));
    }

    /**
     * Etiquetas limpas: sem espaços nas pontas nem repetidos no meio, sem
     * vazias, sem repetidas (ignorando maiúsculas — fica a primeira forma
     * escrita), cada uma com no máximo {@link #MAX_TAG_LENGTH} caracteres e
     * no máximo {@link #MAX_TAGS} no total.
     */
    public static List<String> normalizeTags(java.util.Collection<String> raw) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (String t : raw) {
            if (t == null) {
                continue;
            }
            String clean = t.strip().replaceAll("\\s+", " ");
            if (clean.codePointCount(0, clean.length()) > MAX_TAG_LENGTH) {
                clean = clean.substring(0, clean.offsetByCodePoints(0, MAX_TAG_LENGTH)).strip();
            }
            if (!clean.isEmpty() && seen.add(clean.toLowerCase(java.util.Locale.ROOT)) && out.size() < MAX_TAGS) {
                out.add(clean);
            }
        }
        return List.copyOf(out);
    }

    /** O campo "Etiquetas" do formulário: separadas por vírgula ou ponto e vírgula. */
    public static List<String> parseTagInput(String text) {
        return text == null ? List.of() : normalizeTags(List.of(text.split("[,;]")));
    }

    /** Quando foi para a lixeira (ms); 0 = credencial ativa. */
    public long getDeletedAt() {
        return deletedAt;
    }

    public boolean isTrashed() {
        return deletedAt > 0;
    }

    /** Venceu o prazo da lixeira em {@code now}: sai de vez no próximo salvamento. */
    public boolean trashExpired(long now) {
        return isTrashed() && now - deletedAt >= TRASH_RETENTION_MS;
    }

    /** Esta credencial na lixeira desde {@code now} (identidade, datas e histórico iguais). */
    public PasswordEntry trashed(long now) {
        PasswordEntry e = copy();
        e.deletedAt = Math.max(1, now);
        return e;
    }

    /** Esta credencial de volta da lixeira. */
    public PasswordEntry restored() {
        PasswordEntry e = copy();
        e.deletedAt = 0;
        return e;
    }

    /** true se {@code candidate} já foi uma senha ANTERIOR desta credencial. */
    public boolean usedBefore(String candidate) {
        return history.stream().anyMatch(h -> h.password().equals(candidate));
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
        e.history = history;
        e.deletedAt = deletedAt;
        e.favorite = favorite;
        e.tags = tags;
        e.fields = fields;
        e.totp = totp;
        e.type = type;
        return e;
    }

    /**
     * Esta credencial com outra senha (o resto igual). Para "senha trocada no
     * site" vinda do preenchimento: grave com editedFrom(esta) para a senha
     * antiga ir ao histórico.
     */
    public PasswordEntry withPassword(String value) {
        PasswordEntry e = copy();
        e.password = value == null ? "" : value;
        return e;
    }

    /** Esta credencial com outra conta (o resto igual). Mesmo uso de withPassword. */
    public PasswordEntry withAccount(String value) {
        PasswordEntry e = copy();
        e.account = value == null ? "" : value;
        return e;
    }

    /**
     * Cópia lado a lado, para a junção de cofres (VaultMerge): mesmo
     * conteúdo e datas, mas outro identificador e outro nome, para conviver
     * com a versão que já existe sem substituí-la.
     */
    public PasswordEntry asSideBySideCopy(String newId, String newService) {
        PasswordEntry e = copy();
        e.id = newId;
        e.service = newService;
        e.deletedAt = 0;
        return e;
    }

    /** Esta credencial como NOVA: identificador novo, criada e alterada agora. */
    public PasswordEntry asNew(long now) {
        PasswordEntry e = copy();
        e.id = UUID.randomUUID().toString();
        e.createdAt = now;
        e.updatedAt = now;
        e.unknownJson = Map.of();
        e.history = List.of(); // duplicar/importar não leva senhas antigas de outra credencial
        e.deletedAt = 0;
        return e;
    }

    /**
     * Esta credencial como EDIÇÃO de {@code previous}: mantém o identificador,
     * a data de criação, o histórico e os campos desconhecidos dela; alterada
     * agora. Se a senha mudou, a de antes entra no topo do histórico (que
     * guarda no máximo {@link #HISTORY_LIMIT}; a mais antiga sai).
     */
    public PasswordEntry editedFrom(PasswordEntry previous, long now) {
        PasswordEntry e = copy();
        e.id = previous.id != null ? previous.id : UUID.randomUUID().toString();
        e.createdAt = previous.createdAt;
        e.updatedAt = now;
        e.unknownJson = previous.unknownJson;
        List<PasswordHistoryItem> h = new ArrayList<>(previous.history);
        if (!previous.password.equals(password) && !previous.password.isEmpty()) {
            h.add(0, new PasswordHistoryItem(previous.password, now));
        }
        e.history = List.copyOf(h.subList(0, Math.min(h.size(), HISTORY_LIMIT)));
        return e;
    }

    /**
     * Esta credencial sem o histórico de senhas (botão "Apagar histórico").
     * Identificador e datas ficam iguais: os dados da credencial não mudaram.
     */
    public PasswordEntry withoutHistory() {
        PasswordEntry e = copy();
        e.history = List.of();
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
            "upper", "lower", "numbers", "symbols", "length", "created", "updated", "history", "deleted", "favorite", "tags", "fields", "totp", "type");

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
        if (deletedAt > 0) {
            field(sb, "deleted", String.valueOf(deletedAt));
        }
        if (favorite) {
            field(sb, "favorite", "true");
        }
        if (!tags.isEmpty()) {
            StringBuilder arr = new StringBuilder("[");
            for (String t : tags) {
                arr.append(arr.length() > 1 ? "," : "").append(EntryJson.quote(t));
            }
            field(sb, "tags", arr.append(']').toString());
        }
        if (!TYPE_LOGIN.equals(type)) {
            field(sb, "type", EntryJson.quote(type));
        }
        if (!totp.isEmpty()) {
            field(sb, "totp", EntryJson.quote(totp));
        }
        if (!fields.isEmpty()) {
            StringBuilder arr = new StringBuilder("[");
            for (CustomField f : fields) {
                arr.append(arr.length() > 1 ? "," : "")
                        .append("{\"name\":").append(EntryJson.quote(f.name()))
                        .append(",\"value\":").append(EntryJson.quote(f.value()))
                        .append(",\"hidden\":").append(f.hidden()).append('}');
            }
            field(sb, "fields", arr.append(']').toString());
        }
        if (!history.isEmpty()) {
            StringBuilder arr = new StringBuilder("[");
            for (PasswordHistoryItem h : history) {
                if (arr.length() > 1) {
                    arr.append(',');
                }
                arr.append("{\"password\":").append(EntryJson.quote(h.password()))
                        .append(",\"replaced\":").append(h.replacedAt()).append('}');
            }
            field(sb, "history", arr.append(']').toString());
        }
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
        e.history = history(m.get("history"));
        e.deletedAt = number(m, "deleted");
        if (e.deletedAt < 0) {
            throw new IllegalArgumentException("Campo deleted inválido");
        }
        Object fav = m.get("favorite");
        if (fav != null && !(fav instanceof Boolean)) {
            throw new IllegalArgumentException("Campo favorite deveria ser true/false");
        }
        e.favorite = Boolean.TRUE.equals(fav);
        Object tagsValue = m.get("tags");
        if (tagsValue != null) {
            if (!(tagsValue instanceof EntryJson.Raw raw)) {
                throw new IllegalArgumentException("Campo tags deveria ser uma lista");
            }
            e.tags = normalizeTags(EntryJson.parseStringArray(raw.json()));
        }
        e.totp = text(m, "totp").strip();
        String t = text(m, "type").strip();
        e.type = t.isEmpty() ? TYPE_LOGIN : t;
        Object fieldsValue = m.get("fields");
        if (fieldsValue != null) {
            if (!(fieldsValue instanceof EntryJson.Raw raw)) {
                throw new IllegalArgumentException("Campo fields deveria ser uma lista");
            }
            List<CustomField> parsed = new ArrayList<>();
            for (Map<String, Object> item : EntryJson.parseObjectArray(raw.json())) {
                Object h = item.get("hidden");
                if (h != null && !(h instanceof Boolean)) {
                    throw new IllegalArgumentException("Campo personalizado com hidden inválido");
                }
                parsed.add(new CustomField(text(item, "name"), text(item, "value"), Boolean.TRUE.equals(h)));
            }
            e.fields = normalizeFields(parsed);
        }
        Map<String, String> unknown = new LinkedHashMap<>();
        m.forEach((k, val) -> {
            if (!KNOWN.contains(k)) {
                unknown.put(k, rawJson(val));
            }
        });
        e.unknownJson = unknown.isEmpty() ? Map.of() : Collections.unmodifiableMap(unknown);
        return e;
    }

    /** O campo "history": lista de {"password":..., "replaced":ms}. */
    private static List<PasswordHistoryItem> history(Object v) {
        if (v == null) {
            return List.of();
        }
        if (!(v instanceof EntryJson.Raw raw)) {
            throw new IllegalArgumentException("Campo history deveria ser uma lista");
        }
        List<PasswordHistoryItem> out = new ArrayList<>();
        for (Map<String, Object> item : EntryJson.parseObjectArray(raw.json())) {
            Object pw = item.get("password");
            if (!(pw instanceof String s)) {
                throw new IllegalArgumentException("Item do histórico sem senha");
            }
            out.add(new PasswordHistoryItem(s, number(item, "replaced")));
        }
        return List.copyOf(out);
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
