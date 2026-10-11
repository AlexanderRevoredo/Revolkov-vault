package com.revolkov.vault;

import javafx.animation.Animation;
import javafx.animation.PauseTransition;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.BooleanBinding;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.print.PrinterJob;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.control.cell.PropertyValueFactory;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.Clipboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;
import com.revolkov.vault.model.CustomField;
import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.model.PasswordHistoryItem;
import com.revolkov.vault.service.AppLog;
import com.revolkov.vault.service.AutoBackup;
import com.revolkov.vault.service.BackupFailure;
import com.revolkov.vault.service.BackupPolicy;
import com.revolkov.vault.service.BackupRecord;
import com.revolkov.vault.service.Monogram;
import com.revolkov.vault.service.SecureDelete;
import com.revolkov.vault.service.Totp;
import com.revolkov.vault.service.SecurityReport;
import com.revolkov.vault.service.SiteUrl;
import com.revolkov.vault.ui.AppIcons;
import com.revolkov.vault.ui.UnlockPane;
import com.revolkov.vault.service.ClipboardGuard;
import com.revolkov.vault.service.CsvExporter;
import com.revolkov.vault.service.CsvParser;
import com.revolkov.vault.service.LeakCheckSession;
import com.revolkov.vault.service.LeakCheckSummary;
import com.revolkov.vault.service.MasterPasswordService;
import com.revolkov.vault.service.MasterPasswordPolicy;
import com.revolkov.vault.service.PasswordGenerator;
import com.revolkov.vault.service.PasswordStorage;
import com.revolkov.vault.service.PasswordStrengthEvaluator;
import com.revolkov.vault.service.PwnedPasswordsClient;
import com.revolkov.vault.service.RecoveryPhrase;
import com.revolkov.vault.service.RecoveryPhraseQuiz;
import com.revolkov.vault.service.TrialGate;
import com.revolkov.vault.service.UnlockThrottle;
import com.revolkov.vault.service.UserPreferences;
import com.revolkov.vault.service.VaultCrypto;
import com.revolkov.vault.service.VaultImporter;
import com.revolkov.vault.service.VaultImporter.Field;
import com.revolkov.vault.service.VaultLock;
import com.revolkov.vault.service.VaultReset;
import javafx.util.StringConverter;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.stream.Collectors;
import java.text.MessageFormat;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.ResourceBundle;

/**
 * Classe principal (e única tela) do REVOLKOV VAULT.
 *
 * Em JavaFX, toda aplicação com interface gráfica estende {@link Application}
 * e implementa o método start(), que é chamado automaticamente pelo framework
 * assim que a aplicação termina de inicializar (o método main() lá embaixo só
 * dá o "start" no motor do JavaFX através de launch(args)).
 *
 * Essa classe é dividida em duas partes, na ordem em que aparecem no arquivo:
 * 1. Métodos "build..." que MONTAM a interface (criam botões, campos, tabela).
 * 2. Métodos "on..." que REAGEM a cliques e ações do usuário (a lógica em si).
 */
public class MainApp extends Application {

    // Texto usado no lugar da senha real quando ela está "escondida" na tabela.
    private static final String MASKED_PASSWORD = "••••••••";
    // Nome do app, centralizado aqui para não repetir a string em vários lugares.
    private static final String APP_NAME = "REVOLKOV VAULT";

    // "Serviços" (classes que fazem o trabalho pesado). A tela só chama esses
    // objetos e mostra o resultado na interface — ela não sabe COMO cada coisa
    // é feita (gerar senha, salvar em arquivo, etc.), só QUEM faz.
    private final PasswordGenerator generator = new PasswordGenerator();
    private final MasterPasswordService masterPasswordService = new MasterPasswordService();
    // Só existe depois que o usuário digita a senha mestre: sem a chave
    // derivada dela, não há como ler nem gravar o cofre criptografado.
    private PasswordStorage storage;
    private final PasswordStrengthEvaluator strengthEvaluator = new PasswordStrengthEvaluator();
    // Cliente da verificação de senhas vazadas (Have I Been Pwned). Só é
    // acionado quando o usuário pede — nada de rede na inicialização, a menos
    // que a verificação automática esteja ligada nas preferências.
    private final PwnedPasswordsClient pwnedPasswordsClient = new PwnedPasswordsClient();
    // "Sem limite" nos builds normais; só um build de avaliação (com
    // /trial.properties embutido) devolve limited=true aqui. Ver TrialGate.
    private TrialGate.Status trialStatus = new TrialGate.Status(false, false, null);

    // Lista "observável": é como um ArrayList normal, mas a TableView consegue
    // "escutar" mudanças nela (adicionar/remover) e se atualiza sozinha na tela,
    // sem precisarmos chamar table.refresh() toda vez que a lista muda.
    private final ObservableList<PasswordEntry> entries = FXCollections.observableArrayList();
    /** Trava de instância única (ver acquireInstanceLock). Fica viva até o processo terminar. */
    private static VaultLock instanceLock;

    // Guarda quais credenciais o usuário já revelou (clicou em "Ver senha" e
    // digitou a senha mestre certa) durante essa sessão do app, para que a
    // tabela mostre a senha em texto puro só para essas linhas.
    // Usamos IdentityHashMap (via newSetFromMap) porque queremos comparar os
    // objetos por IDENTIDADE (é exatamente esse objeto na memória?) e não por
    // igualdade de conteúdo — assim, duas senhas iguais mas de linhas diferentes
    // não seriam confundidas.
    private final Set<PasswordEntry> revealedEntries = Collections.newSetFromMap(new IdentityHashMap<>());
    // Histórico de senhas no painel de detalhes: de qual credencial está
    // aberto e de qual foi revelado (com a senha mestre). Outra credencial
    // selecionada = fechado e mascarado de novo (ver historyCard).
    private PasswordEntry historyOpenFor;
    private PasswordEntry historyRevealedFor;

    // Resultado da verificação de vazamentos por credencial, só nesta sessão:
    // ausente = não verificada; 0 = limpa; >0 = quantas vezes apareceu.
    private final Map<PasswordEntry, Long> leakCounts = new IdentityHashMap<>();
    // Quando os números acima foram obtidos (0 = nenhuma consulta nesta sessão)
    // e se a última tentativa desta sessão falhou (sem internet, API fora...).
    // Servem só para a faixa de vazamento do painel de detalhes.
    private long leakCheckedAtThisSession;
    private boolean leakLastAttemptFailed;
    // Quando a última tentativa desta sessão falhou (0 = não falhou), para a
    // página Segurança mostrar a falha em vez de só o resultado anterior.
    private long leakLastFailedAt;
    // Progresso e cancelamento da verificação em andamento (página Segurança).
    private final javafx.beans.property.IntegerProperty leakProgressDone =
            new javafx.beans.property.SimpleIntegerProperty();
    private final javafx.beans.property.IntegerProperty leakProgressTotal =
            new javafx.beans.property.SimpleIntegerProperty();
    private final java.util.concurrent.atomic.AtomicBoolean leakCancelRequested =
            new java.util.concurrent.atomic.AtomicBoolean();

    // Auto-lock por inatividade (ver armIdleLock / autoLock).
    private javafx.animation.Timeline idleTick;
    private long idleDeadline;
    private int autoLockMinutes;
    // Preferência "mostrar a conta na lista" (ver Configurações e credentialCell).
    private boolean showAccountInList = UserPreferences.loadShowAccountInList();
    private boolean idleFiltersInstalled;
    private Label autoLockLabel;

    // Página "Segurança": o card de resultado (refeito por
    // refreshSecurityResult), a aba aberta por último e o modo de verificação
    // (nunca/manual/semanal/mensal) como propriedade, para o botão
    // "Verificar senhas" e o card reagirem quando o modo muda.
    private VBox securityResultBox;
    private VBox attentionBox; // lista "Precisam de atenção" da página Segurança
    private int securityTabIndex;
    private final javafx.beans.property.StringProperty leakCheckMode =
            new javafx.beans.property.SimpleStringProperty(UserPreferences.loadLeakCheckMode());

    // FilteredList "envolve" a lista `entries` e deixa esconder itens que não
    // batem com o texto digitado na busca, sem apagar nada da lista original.
    private FilteredList<PasswordEntry> filteredEntries;

    // Campos da interface guardados como atributos da classe porque precisam
    // ser lidos/alterados por vários métodos diferentes (não só por quem os criou).
    private TextField serviceField;
    private TextField accountField;
    private TextField passwordField;   // guarda a senha em TEXTO PURO (é a "fonte da verdade")
    private PasswordField passwordMask; // versão visual mascarada (••••), espelha o campo acima
    private Button togglePasswordBtn;   // botão do "olho" que alterna entre os dois campos acima
    private TextField urlField;         // formato v2: URL do site (opcional)
    private TextArea notesField;        // formato v2: notas livres (opcional, multi-linha)
    private TextField tagsField;        // etiquetas, separadas por vírgula
    // Campos personalizados no formulário: uma linha por campo (ver addFieldRow).
    private VBox customFieldsBox;
    private final List<FieldRow> fieldRows = new ArrayList<>();
    // Painel de detalhes: de qual credencial os campos OCULTOS estão revelados.
    private PasswordEntry fieldsRevealedFor;
    // Formulário no modo NOTA SEGURA (só título, texto, etiquetas, campos).
    private boolean formIsNote;
    // 2FA no formulário: o link otpauth:// que será salvo ("" = sem código).
    private String formTotp = "";
    private Label formTotpStatus;
    private Button formTotpAdd;
    private Button formTotpRemove;
    // Atualiza o código 2FA e a contagem regressiva no painel de detalhes.
    private javafx.animation.Timeline totpTicker;
    private CheckBox favoriteCheck;
    // Filtro da lista em "Meu cofre": null = todas; FILTER_FAVORITES; ou o nome de uma etiqueta.
    private String vaultFilter;
    private ComboBox<String> filterCombo;
    private static final String FILTER_FAVORITES = "\u0000favorites";
    private static final String FILTER_NOTES = "\u0000notes";
    private ProgressBar strengthBar;
    private Label strengthLabel;
    private boolean passwordVisible;
    private CheckBox upperCheck;
    private CheckBox lowerCheck;
    private CheckBox numberCheck;
    private CheckBox symbolCheck;
    private Spinner<Integer> lengthSpinner;
    // Opções do gerador que não fazem parte da credencial (o formato do cofre
    // não muda): ficam em UserPreferences, valendo para todas.
    private CheckBox excludeAmbiguousCheck;
    private CheckBox passphraseCheck;
    private Spinner<Integer> wordsSpinner;
    /** Mostra/esconde tamanho x palavras no formulário montado por último (os controles são reaproveitados). */
    private Runnable generatorModeApplier = () -> { };
    private TextField searchField;
    private ListView<PasswordEntry> credentialList;
    private Label statusLabel;

    // --- Shell de 3 painéis (nav / lista / detalhes) ---
    private BorderPane pageHost;          // topo = barra de página, centro = a página atual
    private Label pageTitle;
    private Label pageSubtitle;
    private Button primaryAction;         // botão azul da barra de página ("+ Nova credencial")
    private StackPane detailArea;         // painel direito: vazio / detalhes / formulário
    private final Map<String, Button> navButtons = new java.util.LinkedHashMap<>();
    private String currentNav = "vault";
    private ComboBox<String> sortCombo;
    // Enquanto != null, o painel direito mostra o FORMULÁRIO (nova credencial
    // se formEditing==false, edição se true). Ver renderDetail().
    private boolean formOpen;
    // true enquanto TROCAMOS a seleção da lista por código (reverter ou forçar
    // um item). Sem isso, o listener de seleção reentraria e chamaria de novo
    // o diálogo "salvar antes de trocar".
    private boolean switchGuardActive;
    // Layout responsivo do "Meu cofre": em janela estreita, lista e detalhes
    // se ALTERNAM (com um "voltar") em vez de dividir a largura.
    private HBox vaultView;
    private VBox vaultListCol;
    private boolean vaultCompact;
    // Quando não é nulo, significa que o formulário está EDITANDO essa credencial
    // (em vez de criar uma nova). Ver onEdit() e onSave().
    private PasswordEntry editingEntry;
    private Scene scene;
    // Assim como o idioma, o tema vem do settings.properties da última
    // execução. O padrão continua sendo o escuro (ver UserPreferences).
    // Como este campo é lido antes de qualquer janela aparecer, até o diálogo
    // da senha mestre já abre no tema certo.
    private boolean darkMode = UserPreferences.loadDarkMode();
    private Stage primaryStage;
    // Timer (prazo em Configurações, padrão 1 min) que limpa a senha copiada
    // da área de transferência. É um campo (não uma variável local) para que
    // copiar uma senha NOVA cancele o timer da senha ANTERIOR, em vez de
    // deixar vários rodando.
    private PauseTransition clipboardClearTimer;
    // Qual senha o app copiou — limpar (no prazo, ao bloquear, ao sair) só
    // acontece se a área de transferência ainda tiver exatamente ela.
    private final ClipboardGuard clipboardGuard = new ClipboardGuard();
    // Uma verificação de vazamentos por vez; resultado de antes de um
    // bloqueio é descartado. leakCheckRunning espelha o estado para a tela
    // (desabilita "Verificar agora").
    private final LeakCheckSession leakCheckSession = new LeakCheckSession();
    private final javafx.beans.property.BooleanProperty leakCheckRunning =
            new javafx.beans.property.SimpleBooleanProperty(false);
    // Aviso de senhas duplicadas da abertura: fica até ser dispensado.
    private HBox noticeBanner;
    private String noticeText;
    // Timer curto que apaga a mensagem da barra de status. Sem ele, um aviso
    // pontual ("Preferências carregadas...", "Senha gerada.") fica pendurado no
    // rodapé em páginas sem relação nenhuma com aquele evento.
    private PauseTransition statusClearTimer;
    // O idioma vem do settings.properties gravado na última execução (ver
    // UserPreferences), e não de um valor fixo: assim o app sempre abre no
    // idioma que o usuário escolheu da última vez. Na primeira execução, "pt".
    private Locale language = Locale.of(UserPreferences.loadLanguage());
    private ResourceBundle messages = ResourceBundle.getBundle("messages", language);

    /**
     * Ponto de entrada da interface gráfica. O JavaFX chama esse método sozinho
     * depois de launch(args), passando o "Stage" (a janela do sistema operacional).
     */
    @Override
    public void start(Stage stage) {
        // Build de avaliação: se o prazo combinado já venceu, avisa e encerra
        // antes de qualquer coisa. Nos builds normais isto nunca dispara
        // (TrialGate devolve limited=false quando não há /trial.properties).
        trialStatus = TrialGate.evaluate();
        if (trialStatus.expired()) {
            // Prazo vencido: o app não abre mais, MAS os dados são da pessoa.
            // A única coisa liberada é tirar uma cópia (backup .rvkv, que a
            // versão completa restaura) — com a senha mestre e o mesmo limite
            // de tentativas do desbloqueio normal. Nada de ver ou editar.
            if (showTrialExpired() && acquireInstanceLock()) {
                exportAfterTrialExpired();
            }
            Platform.exit();
            return;
        }

        // Instância única: duas janelas gravando o mesmo cofre, cada uma com
        // a sua lista em memória, apagariam o trabalho uma da outra em
        // silêncio. A segunda instância avisa e encerra (ver VaultLock).
        if (!acquireInstanceLock()) {
            Platform.exit();
            return;
        }

        // Antes de mostrar qualquer coisa, o cofre precisa ser criado (na
        // primeira execução) ou desbloqueado com a senha mestre. Se o usuário
        // fechar essa etapa, encerramos o app: sem a chave derivada da senha,
        // não há como descriptografar nada para exibir.
        if (!setUpVault()) {
            Platform.exit();
            return;
        }

        // Descriptografa o cofre e carrega as credenciais para a lista em memória.
        entries.addAll(storage.loadAll());

        // BorderPane divide a janela em regiões: topo, centro, esquerda, direita, baixo.
        // Usamos só "topo" (cabeçalho + formulário) e "centro" (busca + tabela).
        primaryStage = stage;
        showInterface(1280, 720);

        // Os dois avisos abaixo são propositalmente DIFERENTES em intensidade:
        // o lembrete de backup vira um Alert modal (30 dias sem backup é um
        // risco real de perda permanente, merece exigir um clique), enquanto
        // o resumo de senhas duplicadas é uma faixa NÃO modal que fica até ser
        // dispensada (é uma sugestão de higiene, não um risco iminente — um
        // popup a cada abertura do app enquanto o usuário não resolver seria
        // irritante, e sumir em 8 s fazia o aviso passar despercebido).
        checkBackupReminder();
        checkDuplicatePasswordsOnStartup();
        maybeRunScheduledLeakCheck();
    }

    /**
     * Chamado pelo JavaFX ao encerrar (X, Platform.exit depois de cancelar o
     * desbloqueio, etc.). O temporizador da área de transferência morre com
     * o processo, então a senha copiada é apagada aqui — se ainda for ela.
     */
    @Override
    public void stop() {
        runAutoBackup(); // fechar o app = momento do backup automático (se mudou)
        clearClipboardIfOurs();
    }

    /**
     * Backup automático (ver AutoBackup), chamado ao bloquear e ao fechar:
     * se ligado e se o cofre mudou desde o último backup, salva uma cópia na
     * pasta escolhida. Nunca impede o bloqueio nem o fechamento: uma falha é
     * só registrada, e a página Backups mostra o aviso na próxima vez (ao
     * fechar o app já não há tela para mostrar nada).
     */
    private void runAutoBackup() {
        if (storage == null) {
            return;
        }
        Path folder = UserPreferences.loadAutoBackupDir();
        if (folder == null) {
            return;
        }
        long now = System.currentTimeMillis();
        try {
            AutoBackup.Result r = AutoBackup.runIfNeeded(storage, folder, now, false);
            if (r.outcome() == AutoBackup.Outcome.CREATED) {
                UserPreferences.saveLastBackupAt(now);
            }
            UserPreferences.clearAutoBackupFailure();
        } catch (PasswordStorage.BackupNotRecordedException e) {
            // O arquivo existe e confere; só o registro no cofre falhou.
            UserPreferences.saveLastBackupAt(now);
            UserPreferences.clearAutoBackupFailure();
        } catch (IOException e) {
            AppLog.plain("backup automático falhou", e);
            UserPreferences.saveAutoBackupFailure(now, BackupFailure.classify(e, folder.resolve("x.rvkv")).name());
        } catch (RuntimeException e) {
            AppLog.plain("backup automático falhou (erro inesperado)", e);
            UserPreferences.saveAutoBackupFailure(now, BackupFailure.Reason.OTHER.name());
        }
    }

    /**
     * Se o usuário escolheu a verificação de vazamentos automática
     * (semanal/mensal), dispara uma varredura logo depois da abertura — MAS só
     * se já tiver passado o intervalo desde a última. O app não roda em segundo
     * plano: "semanal" na prática é "na primeira abertura depois de 7 dias".
     */
    private void maybeRunScheduledLeakCheck() {
        long intervalDays = switch (UserPreferences.loadLeakCheckMode()) {
            case "weekly" -> 7;
            case "monthly" -> 30;
            default -> 0; // "never" / "manual": não faz nada na abertura
        };
        if (intervalDays == 0 || entries.isEmpty()) {
            return;
        }
        // O instante vem do resumo gravado no cofre; o "leakcheck.lastAt" do
        // settings.properties só vale para quem verificou antes de existir o
        // resumo (não é mais gravado).
        long last = storage.leakCheckSummary().map(LeakCheckSummary::checkedAt)
                .orElseGet(UserPreferences::loadLastLeakCheckAt);
        long daysSince = last == 0
                ? Long.MAX_VALUE
                : java.time.Duration.ofMillis(System.currentTimeMillis() - last).toDays();
        if (daysSince >= intervalDays) {
            runLeakCheck(List.copyOf(entries));
        }
    }

    /**
     * Lembrete de backup: se existe alguma alteração que o último backup não
     * tem e já se passaram 30 dias sem um backup novo, avisa uma vez por
     * abertura do app.
     *
     * IMPORTANTE (escopo desta verificação): o gatilho é qualquer alteração
     * de conteúdo que o último backup não tem — credencial nova, qualquer
     * campo editado, exclusão ou importação que adicionou algo (regra em
     * BackupPolicy; marcado em onSave(), onDelete() e onImport() via
     * UserPreferences.markBackupPendingIfNeeded).
     */
    private void checkBackupReminder() {
        long pendingSince = UserPreferences.loadBackupPendingSince();
        if (pendingSince == 0) {
            return; // nada novo desde o último backup
        }
        long diasSemBackup = java.time.Duration.ofMillis(System.currentTimeMillis() - pendingSince).toDays();
        if (diasSemBackup < 30) {
            return;
        }

        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle(tr("backup.reminder.title"));
        alert.setHeaderText(tr("backup.reminder.header"));
        setWrappingContent(alert, tr("backup.reminder.content"));
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        alert.showAndWait();
    }

    /**
     * Agrupa as credenciais por senha e devolve só os grupos com 2 ou mais —
     * ou seja, senhas reaproveitadas em mais de uma conta.
     */
    private Map<String, List<PasswordEntry>> findDuplicatePasswordGroups() {
        return entries.stream()
                .collect(Collectors.groupingBy(PasswordEntry::getPassword))
                .entrySet().stream()
                .filter(grupo -> grupo.getValue().size() > 1)
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    /**
     * Varredura geral, feita uma vez na abertura do app: se QUALQUER senha
     * estiver repetida entre contas diferentes, mostra uma faixa de aviso
     * acima da barra de status. Não é modal e não some sozinha: fica até o
     * usuário clicar em "Dispensar" (ou até o cofre ser bloqueado).
     */
    private void checkDuplicatePasswordsOnStartup() {
        Map<String, List<PasswordEntry>> grupos = findDuplicatePasswordGroups();
        if (grupos.isEmpty()) {
            return;
        }
        int totalContas = grupos.values().stream().mapToInt(List::size).sum();
        showNotice(tr("status.duplicates.found", totalContas));
    }

    /** Mostra (ou troca o texto de) a faixa de aviso dispensável. */
    private void showNotice(String text) {
        noticeText = text;
        if (noticeBanner == null) {
            return;
        }
        ((Label) noticeBanner.getChildren().get(0)).setText(text == null ? "" : text);
        boolean on = text != null;
        noticeBanner.setVisible(on);
        noticeBanner.setManaged(on);
    }

    private HBox buildNoticeBanner() {
        Label text = new Label();
        text.setWrapText(true);
        text.getStyleClass().add("notice-text");
        HBox.setHgrow(text, Priority.ALWAYS);
        text.setMaxWidth(Double.MAX_VALUE);
        Button dismiss = new Button(tr("notice.dismiss"));
        dismiss.getStyleClass().add("button-ghost");
        dismiss.setOnAction(e -> showNotice(null));
        HBox banner = new HBox(10, text, dismiss);
        banner.getStyleClass().add("notice-banner");
        banner.setAlignment(Pos.CENTER_LEFT);
        return banner;
    }

    /**
     * Aviso pontual, mostrado logo depois de SALVAR uma credencial cuja senha
     * já é usada em outra(s) conta(s). Diferente do resumo da abertura do
     * app, este é um Alert — é o momento em que a informação é mais acionável
     * (o usuário acabou de escolher essa senha, ainda está com o assunto "na
     * cabeça").
     */
    private void showDuplicatePasswordWarning(String service, String otherServices) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle(tr("duplicate.title"));
        alert.setHeaderText(tr("duplicate.header", service, otherServices));
        setWrappingContent(alert, tr("duplicate.content"));
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        alert.showAndWait();
    }

    private static final javafx.css.PseudoClass NAV_ACTIVE = javafx.css.PseudoClass.getPseudoClass("active");

    /**
     * Monta o "shell" de 3 painéis: trilha de navegação à esquerda, área de
     * página no centro (barra de página + conteúdo roteado) e barra de status
     * no rodapé. Substitui o antigo layout de "cabeçalho + formulário + tabela".
     */
    private void showInterface(double width, double height) {
        statusLabel = new Label();
        statusLabel.getStyleClass().add("status-neutral");
        autoLockLabel = new Label();
        autoLockLabel.getStyleClass().add("status-neutral");
        Region sbSpacer = new Region();
        HBox.setHgrow(sbSpacer, Priority.ALWAYS);
        Region sbGap = new Region();
        sbGap.setMinWidth(16);
        HBox statusBar = new HBox(8,
                new Label("🗄  " + tr("statusbar.local")), sbSpacer, statusLabel, sbGap, autoLockLabel);
        statusBar.getStyleClass().add("status-bar");
        statusBar.setAlignment(Pos.CENTER_LEFT);

        pageTitle = new Label();
        pageTitle.getStyleClass().add("page-title");
        pageSubtitle = new Label();
        pageSubtitle.getStyleClass().add("page-subtitle");
        VBox titleBox = new VBox(2, pageTitle, pageSubtitle);
        primaryAction = new Button();
        primaryAction.getStyleClass().add("button-primary");
        Region tbSpacer = new Region();
        HBox.setHgrow(tbSpacer, Priority.ALWAYS);
        HBox pageBar = new HBox(12, titleBox, tbSpacer, primaryAction);
        pageBar.getStyleClass().add("page-bar");
        pageBar.setAlignment(Pos.CENTER_LEFT);

        pageHost = new BorderPane();
        pageHost.setTop(pageBar);
        pageHost.getStyleClass().add("page-host");

        BorderPane shell = new BorderPane();
        shell.setLeft(buildNavRail());
        shell.setCenter(pageHost);
        noticeBanner = buildNoticeBanner();
        shell.setBottom(new VBox(noticeBanner, statusBar));
        showNotice(noticeText); // troca de idioma reconstrói o shell: mantém o aviso

        scene = new Scene(shell, width, height);
        applyTheme(scene);

        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.F, KeyCombination.CONTROL_DOWN),
                () -> { if (searchField != null) searchField.requestFocus(); });
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.F1), this::onShortcuts);
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.L, KeyCombination.CONTROL_DOWN), this::lockVaultManually);
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.N, KeyCombination.CONTROL_DOWN),
                () -> { if ("vault".equals(currentNav)) startNewCredential(); });

        primaryStage.setScene(scene);
        primaryStage.setTitle(trialStatus.limited() && trialStatus.expiresAt() != null
                ? APP_NAME + " — " + tr("trial.title.suffix",
                        TrialGate.formatExpiry(trialStatus.expiresAt(), language))
                : APP_NAME);
        primaryStage.setMinWidth(900);
        primaryStage.setMinHeight(600);
        loadIcon(primaryStage);
        // Fechar pelo X com o formulário alterado: mesma pergunta de trocar de
        // credencial (salvar / descartar / cancelar). Cancelar mantém a janela.
        primaryStage.setOnCloseRequest(e -> {
            if (!confirmLeaveForm(tr("form.close.body"))) {
                e.consume();
            }
        });
        primaryStage.show();

        idleFiltersInstalled = false; // scene nova
        armIdleLock();

        // Preserva a página atual quando showInterface() é chamado de novo
        // (troca de idioma reconstrói o shell inteiro).
        showNav(currentNav != null && navButtons.containsKey(currentNav) ? currentNav : "vault");
    }

    /**
     * (Re)configura o bloqueio automático por inatividade a partir da
     * preferência atual. Os filtros de evento na Scene só são instalados uma
     * vez; re-armar apenas troca/reinicia o temporizador e o rótulo.
     */
    private void armIdleLock() {
        autoLockMinutes = UserPreferences.loadAutoLockMinutes();
        if (idleTick != null) {
            idleTick.stop();
            idleTick = null;
        }
        if (autoLockMinutes <= 0) {
            updateAutoLockLabel();
            return;
        }
        idleDeadline = System.currentTimeMillis() + autoLockMinutes * 60_000L;
        updateAutoLockLabel();
        if (!idleFiltersInstalled && scene != null) {
            Runnable bump = () -> {
                if (autoLockMinutes > 0) {
                    idleDeadline = System.currentTimeMillis() + autoLockMinutes * 60_000L;
                }
            };
            scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, e -> bump.run());
            scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_MOVED, e -> bump.run());
            scene.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> bump.run());
            scene.addEventFilter(javafx.scene.input.ScrollEvent.SCROLL, e -> bump.run());
            idleFiltersInstalled = true;
        }
        // Um pulso por segundo: mostra a contagem regressiva na barra de status
        // e dispara o bloqueio quando o prazo vence.
        idleTick = new javafx.animation.Timeline(new KeyFrame(Duration.seconds(1), e -> {
            if (System.currentTimeMillis() >= idleDeadline) {
                autoLock();
            } else {
                updateAutoLockLabel();
            }
        }));
        idleTick.setCycleCount(Animation.INDEFINITE);
        idleTick.play();
    }

    private void updateAutoLockLabel() {
        if (autoLockLabel == null) {
            return;
        }
        if (autoLockMinutes <= 0) {
            autoLockLabel.setText(tr("autolock.status.off"));
            return;
        }
        long rem = Math.max(0, idleDeadline - System.currentTimeMillis());
        autoLockLabel.setText(tr("autolock.status",
                String.format("%d:%02d", rem / 60_000, (rem % 60_000) / 1000)));
    }

    /** Disparado pelo pulso quando o prazo de inatividade vence: tranca o cofre. */
    private void autoLock() {
        if (idleTick != null) {
            idleTick.stop();
        }
        setStatus(tr("autolock.locked"), false);
        // lockVault() abre um diálogo MODAL (showAndWait) pra pedir a senha de
        // novo. Chamá-lo direto daqui quebra: este método roda DENTRO do pulso
        // do próprio Timeline (idleTick), e o JavaFX proíbe showAndWait durante
        // o processamento de animação — a exceção é engolida silenciosamente
        // pelo próprio motor gráfico (sem travar nem fechar o app), deixando o
        // cofre com as credenciais já limpas da memória só que SEM pedir a
        // senha de volta, exatamente como foi visto na tela. Platform.runLater
        // tira a chamada de dentro do pulso da animação, resolvendo isso.
        Platform.runLater(this::lockVault);
    }

    /** Trilha de navegação à esquerda (marca compacta + destinos + bloquear). */
    private Region buildNavRail() {
        VBox rail = new VBox(4);
        rail.getStyleClass().add("nav-rail");
        rail.setPrefWidth(212);
        rail.setMinWidth(212);

        ImageView logo = new ImageView();
        try (InputStream in = getClass().getResourceAsStream("/icons/icon-48.png")) {
            if (in != null) {
                logo.setImage(new Image(in));
                logo.setFitWidth(26);
                logo.setFitHeight(26);
                logo.setPreserveRatio(true);
            }
        } catch (Exception e) {
            AppLog.fine("falha ao carregar o logo da navegação", e);
        }
        Label brand = new Label(APP_NAME.replace(" ", "\n"));
        brand.getStyleClass().add("nav-brand");
        HBox brandRow = new HBox(8, logo, brand);
        brandRow.setAlignment(Pos.CENTER_LEFT);
        brandRow.getStyleClass().add("nav-brand-row");

        navButtons.clear();
        VBox mainNav = new VBox(4,
                navButton("vault", "🗄", tr("nav.vault")),
                navButton("security", "🛡", tr("nav.security")),
                navButton("backup", "💾", tr("nav.backup")),
                navButton("trash", "🗑", tr("nav.trash")));

        Region spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);

        VBox bottomNav = new VBox(4,
                navButton("settings", "⚙", tr("nav.settings")),
                navButton("help", "❓", tr("nav.help")));

        Button lockBtn = new Button("🔒   " + tr("nav.lock"));
        lockBtn.getStyleClass().add("nav-lock");
        lockBtn.setMaxWidth(Double.MAX_VALUE);
        lockBtn.setOnAction(e -> lockVaultManually());

        rail.getChildren().addAll(brandRow, navDivider(), mainNav, spacer, bottomNav, lockBtn);
        return rail;
    }

    /** Fio fino e discreto entre a marca e os itens de navegação. */
    private Region navDivider() {
        Region d = new Region();
        d.getStyleClass().add("nav-divider");
        d.setMinHeight(1);
        d.setPrefHeight(1);
        d.setMaxWidth(Double.MAX_VALUE);
        VBox.setMargin(d, new Insets(6, 6, 8, 6));
        return d;
    }

    private Button navButton(String id, String icon, String label) {
        Button b = new Button(icon + "   " + label);
        b.getStyleClass().add("nav-item");
        b.setMaxWidth(Double.MAX_VALUE);
        b.setAlignment(Pos.CENTER_LEFT);
        b.setOnAction(e -> showNav(id));
        navButtons.put(id, b);
        return b;
    }

    /** Troca a página do centro e atualiza barra de página + item ativo da nav. */
    private void showNav(String id) {
        currentNav = id;
        formOpen = false;
        clearStatus();
        navButtons.forEach((k, b) -> b.pseudoClassStateChanged(NAV_ACTIVE, k.equals(id)));
        primaryAction.setVisible("vault".equals(id));
        switch (id) {
            case "vault" -> {
                pageTitle.setText(tr("nav.vault"));
                pageSubtitle.setText(vaultCountText());
                primaryAction.setText(tr("vault.new"));
                primaryAction.setOnAction(e -> startNewCredential());
                pageHost.setCenter(buildVaultView());
            }
            case "security" -> pageOf(tr("nav.security"), "", buildSecurityPage());
            case "backup" -> pageOf(tr("nav.backup"), tr("backup.page.subtitle"), buildBackupPage());
            case "trash" -> pageOf(tr("nav.trash"), tr("trash.page.subtitle"), buildTrashPage());
            case "settings" -> pageOf(tr("nav.settings"), "", buildSettingsPage());
            case "help" -> pageOf(tr("nav.help"), "", buildHelpPage());
            default -> { }
        }
    }

    // ------------------------------------------------------------------
    // Página "Lixeira": credenciais excluídas nos últimos 30 dias.
    // ------------------------------------------------------------------

    private Region buildTrashPage() {
        VBox box = pageBody();
        box.getStyleClass().add("trash-page");
        List<PasswordEntry> trash = storage == null ? List.of() : storage.loadTrash();
        if (trash.isEmpty()) {
            Label empty = new Label(tr("trash.empty"));
            empty.setWrapText(true);
            empty.getStyleClass().add("field-help");
            VBox card = new VBox(empty);
            card.getStyleClass().add("detail-card");
            box.getChildren().add(card);
            return box;
        }
        Label count = new Label(tr(trash.size() == 1 ? "trash.count.one" : "trash.count.other", trash.size()));
        count.getStyleClass().add("backup-card-title-secondary");
        HBox.setHgrow(count, Priority.ALWAYS);
        count.setMaxWidth(Double.MAX_VALUE);
        Button emptyAll = new Button(tr("trash.empty.all"));
        emptyAll.getStyleClass().add("button-secondary");
        emptyAll.setMinWidth(Region.USE_PREF_SIZE);
        emptyAll.setOnAction(a -> emptyTrash());
        HBox head = new HBox(12, count, emptyAll);
        head.setAlignment(Pos.CENTER_LEFT);

        VBox list = new VBox();
        list.getStyleClass().add("detail-card");
        long now = System.currentTimeMillis();
        for (PasswordEntry t : trash) {
            if (!list.getChildren().isEmpty()) {
                list.getChildren().add(new Separator());
            }
            list.getChildren().add(trashRow(t, now));
        }
        box.getChildren().addAll(head, list);
        return box;
    }

    private Region trashRow(PasswordEntry t, long now) {
        Region mono = avatarNode(t, "monogram");
        Label name = new Label(t.getService());
        name.getStyleClass().add("cell-name");
        name.setMinWidth(0);
        tooltipWhenTruncated(name);
        long msLeft = t.getDeletedAt() + PasswordEntry.TRASH_RETENTION_MS - now;
        long daysLeft = Math.max(1, (msLeft + 86_399_999L) / 86_400_000L);
        Label when = new Label(tr("trash.row.when", formatDateTime(t.getDeletedAt()),
                tr(daysLeft == 1 ? "trash.days.one" : "trash.days.other", daysLeft)));
        when.getStyleClass().add("detail-dates");
        when.setWrapText(true);
        VBox texts = new VBox(1, name);
        if (!t.getAccount().isBlank()) {
            Label acc = new Label(t.getAccount());
            acc.getStyleClass().add("cell-account");
            acc.setMinWidth(0);
            tooltipWhenTruncated(acc);
            texts.getChildren().add(acc);
        }
        texts.getChildren().add(when);
        texts.setMinWidth(0);
        HBox.setHgrow(texts, Priority.ALWAYS);
        Button restore = new Button(tr("trash.restore"));
        restore.getStyleClass().add("button-secondary");
        restore.setMinWidth(Region.USE_PREF_SIZE);
        restore.setOnAction(a -> restoreFromTrash(t));
        Button purge = new Button(tr("trash.purge"));
        purge.getStyleClass().add("button-ghost");
        purge.setMinWidth(Region.USE_PREF_SIZE);
        purge.setOnAction(a -> purgeFromTrash(t));
        HBox row = new HBox(10, mono, texts, restore, purge);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("trash-row");
        return row;
    }

    private boolean refreshingFilter;
    private boolean filterListenerInstalled;

    /** Opções do filtro: Todas, Favoritas e cada etiqueta usada (em ordem alfabética). */
    private void refreshFilterChoices() {
        if (filterCombo == null) {
            return;
        }
        java.util.TreeMap<String, String> tags = new java.util.TreeMap<>();
        for (PasswordEntry e : entries) {
            for (String t : e.getTags()) {
                tags.putIfAbsent(t.toLowerCase(Locale.ROOT), t);
            }
        }
        // A etiqueta escolhida sumiu (última credencial com ela foi editada/excluída): volta para "Todas".
        if (vaultFilter != null && !FILTER_FAVORITES.equals(vaultFilter) && !FILTER_NOTES.equals(vaultFilter)
                && !tags.containsKey(vaultFilter.toLowerCase(Locale.ROOT))) {
            vaultFilter = null;
        }
        refreshingFilter = true;
        try {
            List<String> items = new ArrayList<>();
            items.add(tr("filter.all"));
            items.add(tr("filter.favorites"));
            items.add(tr("filter.notes"));
            items.addAll(tags.values());
            filterCombo.getItems().setAll(items);
            String selected = vaultFilter == null ? items.get(0)
                    : FILTER_FAVORITES.equals(vaultFilter) ? items.get(1)
                    : FILTER_NOTES.equals(vaultFilter) ? items.get(2)
                    : tags.get(vaultFilter.toLowerCase(Locale.ROOT));
            filterCombo.setValue(selected);
        } finally {
            refreshingFilter = false;
        }
        applyVaultFilter();
    }

    /** Clicar numa etiqueta no painel de detalhes: filtra a lista por ela. */
    private void setVaultFilter(String tag) {
        vaultFilter = tag;
        refreshFilterChoices();
        setStatus(tr("tags.filtered", tag), false);
    }

    /** Busca (nome, conta, site, etiquetas) E filtro (favoritas/etiqueta), juntos. */
    private void applyVaultFilter() {
        if (filteredEntries == null) {
            return;
        }
        String t = searchField == null ? null : searchField.getText();
        String q = t == null ? "" : t.trim().toLowerCase(Locale.ROOT);
        String filter = vaultFilter;
        filteredEntries.setPredicate(en -> {
            if (FILTER_FAVORITES.equals(filter) && !en.isFavorite()) {
                return false;
            }
            if (FILTER_NOTES.equals(filter) && !en.isNote()) {
                return false;
            }
            if (filter != null && !FILTER_FAVORITES.equals(filter) && !FILTER_NOTES.equals(filter) && !en.hasTag(filter)) {
                return false;
            }
            return q.isEmpty()
                    || en.getService().toLowerCase(Locale.ROOT).contains(q)
                    || en.getAccount().toLowerCase(Locale.ROOT).contains(q)
                    || en.getUrl().toLowerCase(Locale.ROOT).contains(q)
                    || en.getTags().stream().anyMatch(tag -> tag.toLowerCase(Locale.ROOT).contains(q))
                    // Campos: o nome sempre; o valor só dos visíveis (oculto não aparece na busca).
                    || en.getFields().stream().anyMatch(f -> f.name().toLowerCase(Locale.ROOT).contains(q)
                            || (!f.hidden() && f.value().toLowerCase(Locale.ROOT).contains(q)));
        });
        if (credentialList != null) {
            credentialList.setPlaceholder(emptyListPlaceholder(filter != null || !q.isEmpty()));
        }
    }

    private Label emptyListPlaceholder(boolean filtered) {
        Label ph = new Label(filtered ? tr("filter.no.match") : tr("empty.hint"));
        ph.getStyleClass().add("empty-hint");
        ph.setWrapText(true);
        return ph;
    }

    /** Estrela do painel de detalhes: marca/desmarca como favorita e grava. */
    private void toggleFavorite(PasswordEntry e) {
        int idx = -1;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i) == e) {
                idx = i;
            }
        }
        if (idx < 0) {
            return;
        }
        PasswordEntry changed = e.withFavorite(!e.isFavorite());
        List<PasswordEntry> updated = new ArrayList<>(entries);
        updated.set(idx, changed);
        if (!persist(updated)) {
            return;
        }
        if (revealedEntries.remove(e)) {
            revealedEntries.add(changed);
        }
        entries.set(idx, changed);
        UserPreferences.markBackupPendingIfNeeded();
        if (credentialList != null) {
            credentialList.getSelectionModel().select(changed);
            // Desmarcar com o filtro "Favoritas": a credencial sai da lista, mas o painel continua nela.
            renderDetail(changed);
            refreshVaultLayout();
        }
        setStatus(tr(changed.isFavorite() ? "favorite.added" : "favorite.removed", changed.getService()), true);
    }

    private void restoreFromTrash(PasswordEntry t) {
        List<PasswordEntry> trash = new ArrayList<>(storage.loadTrash());
        trash.removeIf(x -> x.getId().equals(t.getId()));
        PasswordEntry back = t.restored();
        List<PasswordEntry> updated = new ArrayList<>(entries);
        updated.add(back);
        if (!persist(updated, trash)) {
            return;
        }
        entries.add(back);
        UserPreferences.markBackupPendingIfNeeded();
        showNav("trash");
        setStatus(tr("trash.restored", t.getService()), true);
    }

    private void purgeFromTrash(PasswordEntry t) {
        if (!confirmPermanent(tr("trash.purge.header", t.getService()))) {
            return;
        }
        List<PasswordEntry> trash = new ArrayList<>(storage.loadTrash());
        trash.removeIf(x -> x.getId().equals(t.getId()));
        if (!persist(new ArrayList<>(entries), trash)) {
            return;
        }
        showNav("trash");
        setStatus(tr("trash.purged"), true);
    }

    private void emptyTrash() {
        int n = storage.loadTrash().size();
        if (n == 0 || !confirmPermanent(tr(n == 1 ? "trash.empty.header.one" : "trash.empty.header.other", n))) {
            return;
        }
        if (!persist(new ArrayList<>(entries), List.of())) {
            return;
        }
        showNav("trash");
        setStatus(tr("trash.emptied"), true);
    }

    /** Exclusão definitiva: o texto diz o que some e o que continua nos backups. */
    private boolean confirmPermanent(String header) {
        Alert alert = new Alert(Alert.AlertType.WARNING);
        alert.setTitle(tr("trash.purge.title"));
        alert.setHeaderText(header);
        setWrappingContent(alert, tr("trash.purge.content"));
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        ButtonType deleteType = new ButtonType(tr("trash.purge.confirm"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(cancelType, deleteType);
        // O padrão (Enter) é Cancelar: excluir de vez precisa de um clique de propósito.
        ((Button) alert.getDialogPane().lookupButton(deleteType)).setDefaultButton(false);
        ((Button) alert.getDialogPane().lookupButton(cancelType)).setDefaultButton(true);
        return alert.showAndWait().orElse(cancelType) == deleteType;
    }

    /** "1 credencial" / "N credenciais" — plural simples. */
    private String vaultCountText() {
        long notes = entries.stream().filter(PasswordEntry::isNote).count();
        int logins = (int) (entries.size() - notes);
        String text = tr(logins == 1 ? "vault.count.one" : "vault.count.other", logins);
        return notes == 0 ? text
                : text + " · " + tr(notes == 1 ? "note.count.one" : "note.count.other", notes);
    }

    private void pageOf(String title, String subtitle, Region body) {
        pageTitle.setText(title);
        pageSubtitle.setText(subtitle);
        // A página tem largura máxima (CSS -fx-max-width). Direto na ScrollPane,
        // a altura era calculada para a largura TOTAL da janela, mas o conteúdo
        // ocupava só a máxima: texto que quebra em mais linhas ficava sem altura
        // e era espremido (o "Como sua privacidade é protegida" sumia). O HBox
        // calcula a altura já com a largura que a página realmente vai ter.
        HBox holder = new HBox(body);
        HBox.setHgrow(body, Priority.ALWAYS);
        ScrollPane sp = new ScrollPane(holder);
        sp.setFitToWidth(true);
        sp.getStyleClass().add("page-scroll");
        pageHost.setCenter(sp);
    }

    // ------------------------------------------------------------------
    // Página "Meu cofre": lista à esquerda, detalhes/edição à direita.
    // ------------------------------------------------------------------

    private Region buildVaultView() {
        SortedList<PasswordEntry> sorted = new SortedList<>(entries,
                Comparator.comparing(e -> e.getService().toLowerCase(Locale.ROOT)));
        filteredEntries = new FilteredList<>(sorted, e -> true);

        searchField = new TextField();
        searchField.setPromptText(tr("vault.search"));
        searchField.getStyleClass().add("search-field");
        searchField.textProperty().addListener((o, a, t) -> applyVaultFilter());
        HBox.setHgrow(searchField, Priority.ALWAYS);

        sortCombo = new ComboBox<>();
        sortCombo.getItems().addAll(tr("sort.name.az"), tr("sort.name.za"), tr("sort.account.az"));
        sortCombo.setValue(tr("sort.name.az"));
        sortCombo.valueProperty().addListener((o, a, v) -> {
            if (tr("sort.name.za").equals(v)) {
                sorted.setComparator(Comparator.comparing(
                        (PasswordEntry e) -> e.getService().toLowerCase(Locale.ROOT)).reversed());
            } else if (tr("sort.account.az").equals(v)) {
                sorted.setComparator(Comparator.comparing(e -> e.getAccount().toLowerCase(Locale.ROOT)));
            } else {
                sorted.setComparator(Comparator.comparing(e -> e.getService().toLowerCase(Locale.ROOT)));
            }
        });

        credentialList = new ListView<>(filteredEntries);
        credentialList.getStyleClass().add("credential-list");
        credentialList.setCellFactory(lv -> credentialCell());
        Label ph = new Label(tr("empty.hint"));
        ph.getStyleClass().add("empty-hint");
        ph.setWrapText(true);
        credentialList.setPlaceholder(ph);
        credentialList.getSelectionModel().selectedItemProperty().addListener((o, old, sel) -> {
            if (switchGuardActive) {
                return;
            }
            if (sel != historyOpenFor) {
                historyOpenFor = null; // outra credencial: histórico fechado e mascarado
                historyRevealedFor = null;
            }
            if (sel != fieldsRevealedFor) {
                fieldsRevealedFor = null; // campos ocultos voltam a ficar mascarados
            }
            // Clicar em outra credencial com um formulário aberto: se nada mudou,
            // troca direto; se mudou, pergunta salvar / descartar / cancelar.
            if (formOpen && sel != null) {
                if (!confirmLeaveForm()) {
                    switchGuardActive = true;
                    credentialList.getSelectionModel().select(old);
                    switchGuardActive = false;
                    return;
                }
                // Salvar move a seleção para a credencial recém-salva; aqui a
                // gente traz de volta para a que o usuário realmente clicou.
                if (credentialList.getSelectionModel().getSelectedItem() != sel) {
                    switchGuardActive = true;
                    credentialList.getSelectionModel().select(sel);
                    switchGuardActive = false;
                }
            }
            if (!formOpen) {
                renderDetail(sel);
            }
            refreshVaultLayout();
        });
        credentialList.setOnKeyPressed(ev -> {
            if (ev.getCode() == KeyCode.DELETE && selectedEntry() != null) {
                onDelete();
                ev.consume();
            }
        });

        filterCombo = new ComboBox<>();
        filterCombo.getStyleClass().add("filter-combo");
        filterCombo.setMaxWidth(Double.MAX_VALUE);
        filterCombo.setAccessibleText(tr("filter.label"));
        filterCombo.valueProperty().addListener((o, a, v) -> {
            if (v == null || refreshingFilter) {
                return;
            }
            int i = filterCombo.getItems().indexOf(v);
            vaultFilter = i <= 0 ? null : i == 1 ? FILTER_FAVORITES : i == 2 ? FILTER_NOTES : v;
            applyVaultFilter();
        });
        if (!filterListenerInstalled) { // a página é reconstruída a cada visita; o ouvinte, só uma vez
            entries.addListener((javafx.collections.ListChangeListener<PasswordEntry>) c -> refreshFilterChoices());
            filterListenerInstalled = true;
        }
        refreshFilterChoices();
        applyVaultFilter();

        vaultListCol = new VBox(10, new HBox(8, searchField, sortCombo), filterCombo, credentialList);
        VBox.setVgrow(credentialList, Priority.ALWAYS);
        vaultListCol.getStyleClass().add("list-column");
        vaultListCol.setPrefWidth(340);
        vaultListCol.setMinWidth(260);

        detailArea = new StackPane();
        detailArea.getStyleClass().add("detail-area");
        HBox.setHgrow(detailArea, Priority.ALWAYS);
        // Largura "preferida" zero: o painel de detalhes só fica com o que
        // SOBRA depois da lista. Sem isto, um texto longo nos detalhes (faixa
        // de vazamento, notas) pedia mais espaço e espremia a lista.
        detailArea.setPrefWidth(0);
        detailArea.setMinWidth(0);
        renderDetail(null);

        vaultView = new HBox();
        vaultView.getStyleClass().add("vault-view");
        vaultView.widthProperty().addListener((o, a, w) -> {
            boolean compact = w.doubleValue() > 0 && w.doubleValue() < 820;
            if (compact != vaultCompact) {
                vaultCompact = compact;
                refreshVaultLayout();
            }
        });
        refreshVaultLayout();
        return vaultView;
    }

    /**
     * Decide o que aparece na página "Meu cofre": em janela larga, lista +
     * detalhes lado a lado; em janela estreita, um dos dois de cada vez (o
     * detalhe ganha um "voltar" — ver renderDetail).
     */
    private void refreshVaultLayout() {
        if (vaultView == null) {
            return;
        }
        boolean showDetail = formOpen || selectedEntry() != null;
        if (!vaultCompact) {
            if (!vaultView.getChildren().equals(List.of(vaultListCol, detailArea))) {
                vaultView.getChildren().setAll(vaultListCol, detailArea);
            }
        } else if (showDetail) {
            vaultView.getChildren().setAll(detailArea);
        } else {
            vaultView.getChildren().setAll(vaultListCol);
        }
    }

    private ListCell<PasswordEntry> credentialCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(PasswordEntry e, boolean empty) {
                super.updateItem(e, empty);
                if (empty || e == null) {
                    setGraphic(null);
                    setText(null);
                    return;
                }
                Region mono = avatarNode(e, "monogram");
                Label name = new Label(e.getService());
                name.getStyleClass().add("cell-name");
                tooltipWhenTruncated(name);
                Node nameRow = name;
                if (e.isFavorite()) {
                    name.setMinWidth(0);
                    HBox nr = new HBox(5, name, AppIcons.icon(AppIcons.STAR, 12, "app-icon-star-on"));
                    nr.setAlignment(Pos.CENTER_LEFT);
                    nr.setMinWidth(0);
                    nameRow = nr;
                }
                VBox texts = new VBox(1, nameRow);
                if (e.isNote()) {
                    Label kindLine = new Label(tr("note.kind"));
                    kindLine.getStyleClass().add("cell-account");
                    texts.getChildren().add(kindLine);
                } else if (showAccountInList) {
                    Label acc = new Label(e.getAccount());
                    acc.getStyleClass().add("cell-account");
                    tooltipWhenTruncated(acc);
                    texts.getChildren().add(acc);
                }
                texts.setAlignment(Pos.CENTER_LEFT);
                // Sem isto o texto empurra a célula para além da lista (barra de
                // rolagem horizontal) em vez de ser cortado com "...".
                texts.setMinWidth(0);
                HBox.setHgrow(texts, Priority.ALWAYS);
                HBox row = new HBox(10, mono, texts);
                row.setAlignment(Pos.CENTER_LEFT);
                row.setMinWidth(0);
                // Largura da célula menos o recuo (padding 10+10 e o marcador
                // lateral de 3px da seleção): o nome é cortado dentro disso.
                row.prefWidthProperty().bind(widthProperty().subtract(24));
                row.maxWidthProperty().bind(widthProperty().subtract(24));
                String spoken = showAccountInList && !e.getAccount().isBlank()
                        ? e.getService() + ", " + e.getAccount() : e.getService();
                setAccessibleText(e.isFavorite() ? spoken + ", " + tr("favorite.spoken") : spoken);
                setGraphic(row);
                setText(null);
            }
        };
    }

    private void renderDetail(PasswordEntry e) {
        if (detailArea == null) {
            return;
        }
        stopTotpTicker(); // o código da credencial anterior para de atualizar
        Region content;
        if (formOpen) {
            content = buildCredentialForm();
        } else if (e == null) {
            Label empty = new Label(tr("detail.empty"));
            empty.getStyleClass().add("empty-title");
            content = new StackPane(empty);
        } else {
            content = buildReadDetail(e);
        }
        if (vaultCompact && (formOpen || e != null)) {
            Button back = new Button("←  " + tr("detail.back"));
            back.getStyleClass().add("button-ghost");
            back.setOnAction(a -> {
                formOpen = false;
                editingEntry = null;
                credentialList.getSelectionModel().clearSelection();
                renderDetail(null);
                refreshVaultLayout();
            });
            HBox bar = new HBox(back);
            bar.getStyleClass().add("detail-back-bar");
            VBox.setVgrow(content, Priority.ALWAYS);
            detailArea.getChildren().setAll(new VBox(bar, content));
        } else {
            detailArea.getChildren().setAll(content);
        }
    }

    /** Painel direito no modo LEITURA (conta / senha / site / notas + ações). */
    private Region buildReadDetail(PasswordEntry e) {
        Region mono = avatarNode(e, "detail-monogram");
        Label title = new Label(e.getService());
        title.getStyleClass().add("detail-title");
        tooltipWhenTruncated(title);
        Label kind = new Label(tr(e.isNote() ? "note.kind" : "detail.kind"));
        kind.getStyleClass().add("detail-kind");
        VBox titles = new VBox(2, title, kind);
        titles.setMinWidth(0);
        HBox.setHgrow(titles, Priority.ALWAYS);
        // Hierarquia: "Nova credencial" (barra da página) é o único botão
        // preenchido; "Editar" é secundário neutro; "Mais ações" é só ícone.
        Button editBtn = new Button(tr("edit.short"));
        editBtn.getStyleClass().add("button-secondary");
        editBtn.setMinWidth(Region.USE_PREF_SIZE);
        editBtn.setOnAction(a -> onEdit());
        MenuButton more = new MenuButton();
        more.setGraphic(AppIcons.icon(AppIcons.MORE, 18, "app-icon-dots"));
        more.getStyleClass().add("detail-more");
        more.setTooltip(new Tooltip(tr("detail.more")));
        more.setAccessibleText(tr("detail.more"));
        more.setMinWidth(Region.USE_PREF_SIZE);
        MenuItem miDup = new MenuItem(tr("detail.duplicate"));
        miDup.setOnAction(a -> duplicateSelected());
        MenuItem miDel = new MenuItem(tr("delete.short"));
        miDel.setOnAction(a -> onDelete());
        more.getItems().addAll(miDup, miDel);
        Button star = iconButton(AppIcons.STAR, tr(e.isFavorite() ? "favorite.remove" : "favorite.add"),
                () -> toggleFavorite(e));
        if (e.isFavorite()) {
            star.setGraphic(AppIcons.icon(AppIcons.STAR, 18, "app-icon-star-on"));
        }
        star.setAccessibleRole(javafx.scene.AccessibleRole.TOGGLE_BUTTON);
        HBox head = new HBox(12, mono, titles, star, editBtn, more);
        head.setAlignment(Pos.CENTER_LEFT);
        if (!e.getTags().isEmpty()) {
            javafx.scene.layout.FlowPane chips = new javafx.scene.layout.FlowPane(6, 6);
            for (String t : e.getTags()) {
                Button chip = new Button(t);
                chip.getStyleClass().add("tag-chip");
                chip.setTooltip(new Tooltip(tr("tags.filter.by", t)));
                chip.setOnAction(a -> setVaultFilter(t));
                chips.getChildren().add(chip);
            }
            titles.getChildren().add(chips);
        }
        if (e.isNote()) {
            return noteDetail(e, head);
        }

        boolean revealed = revealedEntries.contains(e);
        Label pwVal = new Label(revealed ? e.getPassword() : MASKED_PASSWORD);
        pwVal.getStyleClass().add(revealed ? "detail-value-mono" : "detail-value");
        if (revealed) {
            tooltipWhenTruncated(pwVal);
        }
        // Mostrar/ocultar: o ícone, a dica e o nome acessível acompanham o estado.
        Button eye = iconButton(revealed ? AppIcons.EYE_OFF : AppIcons.EYE,
                tr(revealed ? "hide" : "reveal"), this::onReveal);
        Button copyPw = new Button(tr("detail.copy.password"));
        copyPw.getStyleClass().add("button-outline");
        copyPw.setMinWidth(Region.USE_PREF_SIZE);
        copyPw.setOnAction(a -> onCopy(e));

        Button copyAcc = iconButton(AppIcons.COPY, tr("detail.copy.account"),
                () -> copyToClipboard(e.getAccount(), tr("status.login.copied"), false));
        copyAcc.setDisable(e.getAccount().isBlank());

        // "Abrir site" só existe quando o endereço é um http(s) de verdade.
        Optional<java.net.URI> site = SiteUrl.browsable(e.getUrl());
        Button openSite = site.map(uri -> {
            Button b = new Button(tr("detail.open.site"));
            b.getStyleClass().add("button-secondary");
            b.setMinWidth(Region.USE_PREF_SIZE);
            b.setOnAction(a -> openExternal(uri));
            return b;
        }).orElse(null);
        Region siteValue = detailValue(e.getUrl().isBlank() ? tr("detail.not.informed") : e.getUrl(),
                e.getUrl().isBlank());

        VBox card = new VBox(
                detailRowNode(tr("account"), detailValue(e.getAccount(), false), copyAcc),
                new Separator(),
                detailRowNode(tr("password"), pwVal, eye, copyPw),
                new Separator(),
                detailRowNode(tr("url"), siteValue, openSite));
        if (e.hasTotp() && UserPreferences.loadTotpEnabled()) {
            card.getChildren().addAll(new Separator(), totpRow(e));
        }
        card.getStyleClass().add("detail-card");

        VBox body = new VBox(16, head, card);
        if (!e.getFields().isEmpty()) {
            body.getChildren().add(customFieldsCard(e));
        }
        if (!e.getNotes().isBlank()) {
            Label nt = new Label(tr("notes"));
            nt.getStyleClass().add("detail-field-label");
            Label nv = new Label(e.getNotes());
            nv.setWrapText(true);
            nv.getStyleClass().add("detail-notes");
            VBox notesCard = new VBox(6, nt, nv);
            notesCard.getStyleClass().add("detail-card");
            body.getChildren().add(notesCard);
        }
        if (!e.getHistory().isEmpty()) {
            body.getChildren().add(historyCard(e));
        }
        body.getChildren().add(leakBanner(e));
        body.getChildren().add(datesLine(e));
        body.getStyleClass().add("detail-body");

        ScrollPane sp = new ScrollPane(body);
        sp.setFitToWidth(true);
        sp.getStyleClass().add("page-scroll");
        return sp;
    }

    /**
     * Faixa com o estado da verificação de vazamentos DESTA senha. Quatro
     * estados bem distintos, cada um com um único ícone:
     *   - encontrada  -> faixa de atenção (âmbar);
     *   - não encontrada / não verificada / falha na consulta -> linha discreta.
     * O texto fala da SENHA, não da conta: aparecer na base do Have I Been Pwned
     * quer dizer que essa sequência de caracteres já vazou em algum lugar, não
     * que este serviço foi invadido.
     */
    private Region leakBanner(PasswordEntry e) {
        Long count = leakCounts.get(e);
        Optional<LeakCheckSummary> summary = storage == null ? Optional.empty() : storage.leakCheckSummary();
        boolean pwned;
        long checkedAt;
        if (count != null) {
            pwned = count > 0;
            checkedAt = leakCheckedAtThisSession;
        } else if (summary.isPresent() && summary.get().affects(e)) {
            pwned = true;
            checkedAt = summary.get().checkedAt();
        } else {
            pwned = false;
            checkedAt = 0;
        }

        String icon;
        String styleClass;
        Label headline = new Label();
        VBox texts = new VBox(2, headline);
        if (pwned) {
            icon = AppIcons.WARNING;
            styleClass = "leak-banner-pwned";
            headline.setText(tr("detail.leak.pwned.title"));
            addLeakLine(texts, tr("detail.leak.pwned.action"));
            if (count != null && count > 0) {
                addLeakLine(texts, tr("detail.leak.pwned.count", count));
            }
        } else if (count != null) {
            icon = AppIcons.CHECK;
            styleClass = "leak-banner-clean";
            headline.setText(tr("detail.leak.clean.title"));
        } else if (leakLastAttemptFailed) {
            icon = AppIcons.INFO;
            styleClass = "leak-banner-failed";
            headline.setText(tr("detail.leak.failed.title"));
            addLeakLine(texts, tr("detail.leak.failed.action"));
        } else {
            icon = AppIcons.INFO;
            styleClass = "leak-banner-unchecked";
            boolean checkingOff = "never".equals(UserPreferences.loadLeakCheckMode());
            headline.setText(checkingOff ? tr("detail.leak.off.title") : tr("detail.leak.unchecked.title"));
        }
        if (checkedAt > 0) {
            addLeakLine(texts, tr("detail.leak.checked.at", formatDateTime(checkedAt)));
        }
        headline.getStyleClass().add("leak-headline");
        headline.setWrapText(true);
        texts.setMinWidth(0);
        HBox.setHgrow(texts, Priority.ALWAYS);
        HBox banner = new HBox(10, AppIcons.icon(icon, 18), texts);
        banner.setAlignment(Pos.TOP_LEFT);
        banner.getStyleClass().addAll("leak-banner", styleClass);
        banner.setAccessibleRole(javafx.scene.AccessibleRole.TEXT);
        banner.setAccessibleText(String.join(" ", texts.getChildren().stream()
                .map(n -> ((Label) n).getText()).toList()));
        return banner;
    }

    /**
     * "Senhas anteriores (N)": recolhido por padrão. Aberto, lista as senhas
     * que esta credencial já teve, mascaradas, com a data em que foram
     * trocadas. Mostrar e copiar pedem a senha mestre, como a senha atual.
     */
    private Region historyCard(PasswordEntry e) {
        boolean open = historyOpenFor == e;
        boolean revealed = open && historyRevealedFor == e;
        Button toggle = new Button(tr("detail.history.title", e.getHistory().size()));
        toggle.getStyleClass().add("disclosure");
        toggle.setGraphic(disclosureArrow(open));
        toggle.setAccessibleRole(javafx.scene.AccessibleRole.TOGGLE_BUTTON);
        toggle.setOnAction(a -> {
            historyOpenFor = open ? null : e;
            historyRevealedFor = null; // fechar sempre volta a mascarar
            renderDetail(e);
        });
        VBox card = new VBox(4, toggle);
        card.getStyleClass().addAll("detail-card", "history-card");
        if (!open) {
            return card;
        }
        Label help = new Label(tr("detail.history.help"));
        help.setWrapText(true);
        help.getStyleClass().add("field-help");
        card.getChildren().add(help);
        List<PasswordHistoryItem> items = e.getHistory();
        for (int i = 0; i < items.size(); i++) {
            PasswordHistoryItem h = items.get(i);
            Label value = new Label(revealed ? h.password() : MASKED_PASSWORD);
            value.getStyleClass().add(revealed ? "detail-value-mono" : "detail-value");
            value.setMinWidth(0);
            if (revealed) {
                tooltipWhenTruncated(value);
            }
            Label when = new Label(h.replacedAt() > 0
                    ? tr("detail.history.replaced", formatDateTime(h.replacedAt()))
                    : tr("detail.history.replaced.unknown"));
            when.getStyleClass().add("detail-dates");
            VBox texts = new VBox(1, value, when);
            texts.setMinWidth(0);
            HBox.setHgrow(texts, Priority.ALWAYS);
            Button copy = iconButton(AppIcons.COPY, tr("detail.history.copy"), () -> {
                if (askMasterPassword()) {
                    copyToClipboard(h.password());
                }
            });
            HBox row = new HBox(10, texts, copy);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add("history-row");
            card.getChildren().addAll(new Separator(), row);
        }
        Button reveal = new Button(tr(revealed ? "detail.history.hide" : "detail.history.reveal"));
        reveal.getStyleClass().add("button-secondary");
        reveal.setOnAction(a -> {
            if (revealed) {
                historyRevealedFor = null;
            } else if (askMasterPassword()) {
                historyRevealedFor = e;
            } else {
                return;
            }
            renderDetail(e);
        });
        Button clear = new Button(tr("detail.history.clear"));
        clear.getStyleClass().add("button-secondary");
        clear.setOnAction(a -> clearHistory(e));
        HBox actions = new HBox(8, reveal, clear);
        actions.getStyleClass().add("history-actions");
        card.getChildren().add(actions);
        return card;
    }

    /**
     * Cartão "Campos personalizados" do painel de detalhes. Ocultos aparecem
     * mascarados; o olho (senha mestre) revela todos os ocultos desta
     * credencial de uma vez. Copiar um oculto pede a senha mestre e limpa a
     * área de transferência depois, como a senha; um visível copia direto.
     */
    private Region customFieldsCard(PasswordEntry e) {
        boolean revealed = fieldsRevealedFor == e;
        Label title = new Label(tr("fields.title"));
        title.getStyleClass().add("custom-fields-title");
        VBox card = new VBox(title);
        card.getStyleClass().addAll("detail-card", "custom-fields-card");
        for (CustomField f : e.getFields()) {
            boolean masked = f.hidden() && !revealed;
            Label value = new Label(masked ? MASKED_PASSWORD : f.value());
            value.getStyleClass().add(f.hidden() && revealed ? "detail-value-mono" : "detail-value");
            value.setMinWidth(0);
            if (!masked) {
                tooltipWhenTruncated(value);
            }
            Button eye = f.hidden() ? iconButton(revealed ? AppIcons.EYE_OFF : AppIcons.EYE,
                    tr(revealed ? "fields.hide" : "fields.reveal"), () -> {
                        if (fieldsRevealedFor == e) {
                            fieldsRevealedFor = null;
                        } else if (askMasterPassword()) {
                            fieldsRevealedFor = e;
                        } else {
                            return;
                        }
                        renderDetail(e);
                    }) : null;
            Button copy = iconButton(AppIcons.COPY, tr("fields.copy", f.name()), () -> {
                if (!f.hidden()) {
                    copyToClipboard(f.value(), tr("fields.copied", f.name()), false);
                } else if (askMasterPassword()) {
                    copyToClipboard(f.value());
                }
            });
            copy.setDisable(f.value().isEmpty());
            // Nome ACIMA do valor: nomes de campo costumam ser longos ("Pergunta
            // de segurança") e não cabem na coluna fixa de rótulos do cartão principal.
            Label nameLabel = new Label(f.name());
            nameLabel.getStyleClass().add("detail-field-label");
            nameLabel.setMinWidth(0);
            tooltipWhenTruncated(nameLabel);
            VBox texts = new VBox(2, nameLabel, value);
            texts.setMinWidth(0);
            HBox.setHgrow(texts, Priority.ALWAYS);
            HBox row = new HBox(10, texts);
            if (eye != null) {
                row.getChildren().add(eye);
            }
            row.getChildren().add(copy);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().addAll("detail-row", "custom-field-detail-row");
            if (card.getChildren().size() > 1) {
                card.getChildren().add(new Separator());
            }
            card.getChildren().add(row);
        }
        return card;
    }

    /**
     * Painel de uma NOTA SEGURA: o texto (com copiar), os campos
     * personalizados e as datas. Sem senha, site, 2FA nem verificação de
     * vazamentos.
     */
    private Region noteDetail(PasswordEntry e, Region head) {
        Label label = new Label(tr("note.text"));
        label.getStyleClass().add("detail-field-label");
        HBox.setHgrow(label, Priority.ALWAYS);
        label.setMaxWidth(Double.MAX_VALUE);
        Button copy = iconButton(AppIcons.COPY, tr("note.copy"),
                () -> copyToClipboard(e.getNotes(), tr("note.copied"), true));
        copy.setDisable(e.getNotes().isEmpty());
        HBox top = new HBox(10, label, copy);
        top.setAlignment(Pos.CENTER_LEFT);
        Label text = new Label(e.getNotes().isEmpty() ? tr("note.empty") : e.getNotes());
        text.setWrapText(true);
        text.getStyleClass().add(e.getNotes().isEmpty() ? "detail-value-placeholder" : "detail-notes");
        VBox card = new VBox(6, top, text);
        card.getStyleClass().addAll("detail-card", "note-card");
        VBox body = new VBox(16, head, card);
        if (!e.getFields().isEmpty()) {
            body.getChildren().add(customFieldsCard(e));
        }
        body.getChildren().add(datesLine(e));
        body.getStyleClass().add("detail-body");
        ScrollPane sp = new ScrollPane(body);
        sp.setFitToWidth(true);
        sp.getStyleClass().add("page-scroll");
        return sp;
    }

    /**
     * Linha "Código 2FA" do painel de detalhes: o código atual (em dois
     * grupos, "123 456") e quantos segundos faltam para trocar, atualizados a
     * cada segundo. Copiar não pede a senha mestre — o código vale só alguns
     * segundos —, mas sai da área de transferência no prazo, como a senha.
     */
    private Region totpRow(PasswordEntry e) {
        Totp.Config cfg;
        try {
            cfg = Totp.parse(e.getTotp());
        } catch (Totp.InvalidTotpException ex) {
            return detailRowNode(tr("totp.code"), detailValue(tr("totp.invalid.stored"), true));
        }
        Label code = new Label();
        code.getStyleClass().add("totp-code");
        Label left = new Label();
        left.getStyleClass().add("totp-left");
        ProgressBar bar = new ProgressBar(1);
        bar.getStyleClass().add("totp-bar");
        bar.setPrefWidth(46);
        bar.setMaxHeight(6);
        String[] current = new String[1];
        Runnable update = () -> {
            long now = System.currentTimeMillis();
            current[0] = cfg.codeAt(now);
            code.setText(Totp.grouped(current[0]));
            int secs = cfg.secondsLeft(now);
            left.setText(tr("totp.seconds", secs));
            bar.setProgress(secs / (double) cfg.period());
            left.getStyleClass().remove("totp-left-ending");
            if (secs <= 5) {
                left.getStyleClass().add("totp-left-ending");
            }
        };
        update.run();
        totpTicker = new javafx.animation.Timeline(new KeyFrame(Duration.seconds(1), ev -> update.run()));
        totpTicker.setCycleCount(Animation.INDEFINITE);
        totpTicker.play();
        HBox value = new HBox(10, code, bar, left);
        value.setAlignment(Pos.CENTER_LEFT);
        value.setMinWidth(0);
        Button copy = iconButton(AppIcons.COPY, tr("totp.copy"),
                () -> copyToClipboard(cfg.codeAt(System.currentTimeMillis()), tr("totp.copied"), true));
        return detailRowNode(tr("totp.code"), value, copy);
    }

    private void stopTotpTicker() {
        if (totpTicker != null) {
            totpTicker.stop();
            totpTicker = null;
        }
    }

    /** Texto do formulário sobre o 2FA desta credencial ("Nenhum" / "Configurado: Emissor"). */
    private void refreshFormTotp() {
        if (formTotpStatus == null) {
            return;
        }
        if (formTotp.isEmpty()) {
            formTotpStatus.setText(tr("totp.form.none"));
            formTotpAdd.setText(tr("totp.form.add"));
        } else {
            String who;
            try {
                Totp.Config c = Totp.parse(formTotp);
                who = !c.issuer().isEmpty() ? c.issuer() : c.label();
            } catch (Totp.InvalidTotpException ex) {
                who = "";
            }
            formTotpStatus.setText(who.isEmpty() ? tr("totp.form.set") : tr("totp.form.set.named", who));
            formTotpAdd.setText(tr("totp.form.replace"));
        }
        formTotpRemove.setVisible(!formTotp.isEmpty());
        formTotpRemove.setManaged(!formTotp.isEmpty());
    }

    /**
     * Diálogo "Adicionar código 2FA": cola-se a chave secreta ou o link
     * otpauth:// que o site mostra. Enquanto digita, mostra o código que essa
     * chave gera AGORA, para conferir com o site antes de salvar. Na primeira
     * vez, avisa que guardar senha e 2FA juntos enfraquece o segundo fator.
     */
    private void onAddTotp() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(tr("totp.add.title"));
        dialog.setHeaderText(tr("totp.add.header"));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);
        TextField input = new TextField();
        input.setPromptText(tr("totp.add.prompt"));
        Label help = new Label(tr("totp.add.help"));
        help.setWrapText(true);
        help.getStyleClass().add("field-help");
        Label preview = new Label(" ");
        preview.setWrapText(true);
        preview.getStyleClass().add("totp-preview");
        VBox content = new VBox(10, input, preview, help);
        content.setPrefWidth(460);
        dialog.getDialogPane().setContent(content);
        ButtonType use = new ButtonType(tr("totp.add.use"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().setAll(use, cancel);
        Node useBtn = dialog.getDialogPane().lookupButton(use);
        useBtn.setDisable(true);
        Totp.Config[] parsed = new Totp.Config[1];
        input.textProperty().addListener((o, a, t) -> {
            try {
                parsed[0] = Totp.parse(t);
                preview.setText(tr("totp.add.preview", Totp.grouped(parsed[0].codeAt(System.currentTimeMillis()))));
                preview.getStyleClass().remove("totp-preview-error");
                useBtn.setDisable(false);
            } catch (Totp.InvalidTotpException ex) {
                parsed[0] = null;
                preview.setText(t == null || t.isBlank() ? " "
                        : tr("totp.error." + ex.reason().name().toLowerCase(Locale.ROOT)));
                if (!preview.getStyleClass().contains("totp-preview-error")) {
                    preview.getStyleClass().add("totp-preview-error");
                }
                useBtn.setDisable(true);
            }
        });
        Platform.runLater(input::requestFocus);
        if (dialog.showAndWait().orElse(cancel) != use || parsed[0] == null) {
            return;
        }
        if (!UserPreferences.loadTotpWarned()) {
            Alert warn = new Alert(Alert.AlertType.WARNING);
            warn.setTitle(tr("totp.warn.title"));
            warn.setHeaderText(tr("totp.warn.header"));
            setWrappingContent(warn, tr("totp.warn.content"));
            applyTheme(warn.getDialogPane());
            loadDialogIcon(warn);
            ButtonType ok = new ButtonType(tr("totp.warn.ok"), ButtonBar.ButtonData.OK_DONE);
            ButtonType back = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
            warn.getButtonTypes().setAll(back, ok);
            if (warn.showAndWait().orElse(back) != ok) {
                return;
            }
            UserPreferences.saveTotpWarned();
        }
        formTotp = parsed[0].toUri();
        refreshFormTotp();
    }

    /** Configurações → "Apagar todos os códigos 2FA": tira o link de todas as credenciais. */
    private void onClearAllTotp() {
        long n = entries.stream().filter(PasswordEntry::hasTotp).count();
        if (n == 0) {
            return;
        }
        Alert alert = new Alert(Alert.AlertType.WARNING);
        alert.setTitle(tr("totp.clear.title"));
        alert.setHeaderText(tr(n == 1 ? "totp.clear.header.one" : "totp.clear.header.other", n));
        setWrappingContent(alert, tr("totp.clear.content"));
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        ButtonType del = new ButtonType(tr("totp.clear.confirm"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(cancel, del);
        ((Button) alert.getDialogPane().lookupButton(del)).setDefaultButton(false);
        ((Button) alert.getDialogPane().lookupButton(cancel)).setDefaultButton(true);
        if (alert.showAndWait().orElse(cancel) != del) {
            return;
        }
        List<PasswordEntry> updated = new ArrayList<>();
        for (PasswordEntry e : entries) {
            updated.add(e.hasTotp() ? e.withTotp("") : e);
        }
        if (!persist(updated)) {
            return;
        }
        revealedEntries.clear();
        entries.setAll(updated);
        UserPreferences.markBackupPendingIfNeeded();
        showNav("settings");
        setStatus(tr("totp.cleared"), true);
    }

    /** Uma linha do formulário de campos: nome, valor (mascarado se oculto), "Oculto", remover. */
    private static final class FieldRow {
        final TextField name = new TextField();
        final TextField plain = new TextField();
        final PasswordField mask = new PasswordField();
        final CheckBox hidden = new CheckBox();
        final StackPane valueHolder = new StackPane();
        HBox node;
        // Valor oculto que veio do cofre: desmarcar "Oculto" pede a senha mestre.
        boolean protectedValue;
        boolean reverting;
    }

    private FieldRow addFieldRow(CustomField f, boolean fromVault) {
        FieldRow row = new FieldRow();
        row.name.setPromptText(tr("fields.name.prompt"));
        row.name.setText(f.name());
        row.name.setPrefColumnCount(10);
        row.plain.setPromptText(tr("fields.value.prompt"));
        row.mask.setPromptText(tr("fields.value.prompt"));
        row.plain.textProperty().bindBidirectional(row.mask.textProperty());
        row.plain.setText(f.value());
        row.valueHolder.getChildren().addAll(row.plain, row.mask);
        HBox.setHgrow(row.valueHolder, Priority.ALWAYS);
        row.hidden.setText(tr("fields.hidden"));
        row.hidden.setSelected(f.hidden());
        row.protectedValue = fromVault && f.hidden() && !f.value().isEmpty();
        Runnable showValue = () -> {
            row.plain.setVisible(!row.hidden.isSelected());
            row.mask.setVisible(row.hidden.isSelected());
        };
        showValue.run();
        row.hidden.selectedProperty().addListener((o, was, is) -> {
            if (row.reverting) {
                return;
            }
            if (!is && row.protectedValue) {
                if (!askMasterPassword()) {
                    row.reverting = true;
                    row.hidden.setSelected(true);
                    row.reverting = false;
                    return;
                }
                row.protectedValue = false;
            }
            showValue.run();
        });
        Button remove = iconButton(AppIcons.CLOSE, tr("fields.remove"), () -> {
            customFieldsBox.getChildren().remove(row.node);
            fieldRows.remove(row);
        });
        row.node = new HBox(8, row.name, row.valueHolder, row.hidden, remove);
        row.node.setAlignment(Pos.CENTER_LEFT);
        row.node.getStyleClass().add("custom-field-row");
        fieldRows.add(row);
        customFieldsBox.getChildren().add(row.node);
        return row;
    }

    private void setFormFields(List<CustomField> fields) {
        if (customFieldsBox == null) {
            return;
        }
        fieldRows.clear();
        customFieldsBox.getChildren().clear();
        for (CustomField f : fields) {
            addFieldRow(f, true);
        }
    }

    /** O que está no formulário, já normalizado (linhas vazias somem). */
    private List<CustomField> formFields() {
        List<CustomField> raw = new ArrayList<>();
        for (FieldRow r : fieldRows) {
            raw.add(new CustomField(r.name.getText(), r.plain.getText(), r.hidden.isSelected()));
        }
        return PasswordEntry.normalizeFields(raw);
    }

    /** "Apagar histórico": confirma e regrava a credencial sem as senhas anteriores. */
    private void clearHistory(PasswordEntry e) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.setTitle(tr("detail.history.clear.title"));
        alert.setHeaderText(tr("detail.history.clear.header", e.getService()));
        setWrappingContent(alert, tr("detail.history.clear.content"));
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        ButtonType clearType = new ButtonType(tr("detail.history.clear"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(clearType, cancelType);
        if (alert.showAndWait().orElse(cancelType) != clearType) {
            return;
        }
        int idx = -1;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i) == e) {
                idx = i;
            }
        }
        if (idx < 0) {
            return;
        }
        PasswordEntry cleaned = e.withoutHistory();
        List<PasswordEntry> updated = new ArrayList<>(entries);
        updated.set(idx, cleaned);
        if (!persist(updated)) {
            return; // erro já mostrado; nada mudou na tela
        }
        if (revealedEntries.remove(e)) {
            revealedEntries.add(cleaned);
        }
        entries.set(idx, cleaned);
        historyOpenFor = null;
        historyRevealedFor = null;
        if (credentialList != null) {
            credentialList.getSelectionModel().select(cleaned);
        }
        renderDetail(cleaned);
        setStatus(tr("detail.history.cleared"), true);
    }

    /** A senha nova é uma que esta credencial já usou: avisa e deixa voltar. */
    private boolean confirmReusePrevious(String service) {
        Alert alert = new Alert(Alert.AlertType.WARNING);
        alert.setTitle(tr("history.reuse.title"));
        alert.setHeaderText(tr("history.reuse.header", service));
        setWrappingContent(alert, tr("history.reuse.content"));
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        ButtonType useType = new ButtonType(tr("history.reuse.use"), ButtonBar.ButtonData.OTHER);
        ButtonType backType = new ButtonType(tr("history.reuse.back"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(backType, useType);
        return alert.showAndWait().orElse(backType) == useType;
    }

    /**
     * "Criada em … · Alterada em …" (formato v3). Credenciais de antes do v3
     * não têm essas datas — o app não inventa: diz que são desconhecidas.
     */
    private Label datesLine(PasswordEntry e) {
        String text;
        if (e.getCreatedAt() <= 0 && e.getUpdatedAt() <= 0) {
            text = tr("detail.dates.unknown");
        } else if (e.getCreatedAt() <= 0) {
            text = tr("detail.dates.updated.only", formatDateTime(e.getUpdatedAt()));
        } else if (e.getUpdatedAt() <= e.getCreatedAt()) {
            text = tr("detail.dates.created", formatDateTime(e.getCreatedAt()));
        } else {
            text = tr("detail.dates.both", formatDateTime(e.getCreatedAt()), formatDateTime(e.getUpdatedAt()));
        }
        Label l = new Label(text);
        l.setWrapText(true);
        l.getStyleClass().add("detail-dates");
        return l;
    }

    private static void addLeakLine(VBox texts, String text) {
        Label l = new Label(text);
        l.setWrapText(true);
        l.getStyleClass().add("leak-detail");
        texts.getChildren().add(l);
    }

    /** Valor de uma linha do cartão: cortado com "..." e dica com o texto inteiro. */
    private Label detailValue(String text, boolean placeholder) {
        Label v = new Label(text);
        v.getStyleClass().add(placeholder ? "detail-value-placeholder" : "detail-value");
        v.setMinWidth(0);
        if (!placeholder) {
            tooltipWhenTruncated(v);
        }
        return v;
    }

    /**
     * Mostra o texto completo numa dica SÓ quando ele não coube e foi cortado
     * com "...". Mede o texto com a mesma fonte do rótulo e compara com a
     * largura disponível, refazendo a conta quando a largura muda.
     */
    private static void tooltipWhenTruncated(Label label) {
        Tooltip tip = new Tooltip();
        tip.textProperty().bind(label.textProperty());
        tip.setWrapText(true);
        tip.setMaxWidth(480);
        Runnable check = () -> {
            javafx.scene.text.Text probe = new javafx.scene.text.Text(label.getText());
            probe.setFont(label.getFont());
            double available = label.getWidth() - label.snappedLeftInset() - label.snappedRightInset();
            boolean truncated = label.getWidth() > 0 && probe.getLayoutBounds().getWidth() > available + 0.5;
            label.setTooltip(truncated ? tip : null);
        };
        label.widthProperty().addListener((o, a, b) -> check.run());
        label.textProperty().addListener((o, a, b) -> check.run());
        label.fontProperty().addListener((o, a, b) -> check.run());
    }

    /**
     * Uma linha "rótulo — valor — [ações]" do cartão de detalhes. Todas as
     * linhas partilham o mesmo esqueleto: rótulo com largura fixa à esquerda,
     * valor que cresce e ocupa o meio, ações alinhadas à direita. É o que faz
     * conta, senha e site ficarem alinhados na vertical.
     */
    private Region detailRowNode(String label, Node value, Node... trailing) {
        Label l = new Label(label);
        l.getStyleClass().add("detail-field-label");
        // Largura FIXA do rótulo: é o que alinha os valores de todas as linhas.
        l.setMinWidth(88);
        l.setPrefWidth(88);
        l.setMaxWidth(88);
        HBox row = new HBox(10, l);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("detail-row");
        if (value != null) {
            HBox.setHgrow(value, Priority.ALWAYS);
            if (value instanceof Region region) {
                region.setMaxWidth(Double.MAX_VALUE);
            }
            row.getChildren().add(value);
        } else {
            Region gap = new Region();
            HBox.setHgrow(gap, Priority.ALWAYS);
            row.getChildren().add(gap);
        }
        for (Node n : trailing) {
            if (n != null) {
                row.getChildren().add(n);
            }
        }
        return row;
    }

    /**
     * Botão só-ícone (copiar conta, mostrar/ocultar senha). Sem texto visível,
     * então a dica e o nome acessível (leitor de tela) dizem o que ele faz.
     * Área de clique de 34x34, igual à altura dos botões com texto.
     */
    private Button iconButton(String iconPath, String label, Runnable action) {
        Button b = new Button();
        b.setGraphic(AppIcons.icon(iconPath, 18));
        b.getStyleClass().add("icon-button");
        b.setTooltip(new Tooltip(label));
        b.setAccessibleText(label);
        b.setMinWidth(Region.USE_PREF_SIZE);
        b.setOnAction(e -> action.run());
        return b;
    }

    /** Abre no navegador um endereço já validado por {@link SiteUrl#browsable}. */
    private void openExternal(java.net.URI uri) {
        try {
            if (java.awt.Desktop.isDesktopSupported()
                    && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE)) {
                java.awt.Desktop.getDesktop().browse(uri);
            }
        } catch (Exception e) {
            AppLog.plain("falha ao abrir a URL no navegador", e);
        }
    }

    /**
     * Avatar de uma credencial: monograma gerado aqui mesmo (iniciais + cor
     * da paleta própria — ver Monogram), sem logotipo de terceiros. Depende só
     * do nome do serviço, então é igual na lista, nos detalhes e depois de
     * reiniciar. Três letras (siglas como "DIO") usam uma fonte um pouco menor.
     */
    private Region avatarNode(PasswordEntry e, String sizeStyleClass) {
        if (e.isNote()) {
            // Nota segura: um selo próprio (folha com linhas), não as iniciais.
            Label note = new Label();
            note.setGraphic(AppIcons.icon(AppIcons.NOTE, "detail-monogram".equals(sizeStyleClass) ? 26 : 18,
                    "app-icon-on-avatar"));
            note.getStyleClass().addAll(sizeStyleClass, "monogram-note");
            note.setMinSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
            note.setAccessibleRole(javafx.scene.AccessibleRole.NODE);
            return note;
        }
        String initials = Monogram.initials(e.getService());
        Label mono = new Label(initials);
        mono.getStyleClass().add(sizeStyleClass);
        if (initials.length() >= 3) {
            mono.getStyleClass().add(sizeStyleClass + "-3");
        }
        mono.setStyle("-fx-background-color: " + Monogram.color(e.getService()) + ";");
        mono.setMinSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        // O nome do serviço já está ao lado; o selo é só decoração.
        mono.setAccessibleRole(javafx.scene.AccessibleRole.NODE);
        return mono;
    }

    private PasswordEntry selectedEntry() {
        return credentialList == null ? null : credentialList.getSelectionModel().getSelectedItem();
    }

    private void startNewCredential() {
        if (!"vault".equals(currentNav)) {
            showNav("vault");
        }
        // Já existe um formulário aberto? Não apagar em silêncio: pergunta se
        // quer salvar / descartar / cancelar (mesmo fluxo de trocar de item).
        if (!confirmLeaveForm()) {
            renderDetail(null);
            refreshVaultLayout();
            return;
        }
        editingEntry = null;
        clearFormFields();
        formOpen = true;
        renderDetail(null);
        refreshVaultLayout();
    }

    /** true se algum campo do formulário de credencial tem conteúdo digitado. */
    private boolean formHasContent() {
        if (serviceField == null) {
            return false;
        }
        return !isBlank(serviceField.getText())
                || !isBlank(accountField.getText())
                || !isBlank(passwordField.getText())
                || !isBlank(urlField.getText())
                || !isBlank(notesField.getText())
                || !isBlank(tagsField.getText())
                || favoriteCheck.isSelected()
                || !formFields().isEmpty()
                || !formTotp.isEmpty();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static boolean textEquals(String a, String b) {
        return (a == null ? "" : a.strip()).equals(b == null ? "" : b.strip());
    }

    /**
     * Há diferença entre o que está no formulário e a credencial de origem?
     * Numa credencial NOVA, "sujo" é ter qualquer campo preenchido. Numa
     * EDIÇÃO, é qualquer campo diferente do original — senha em branco conta
     * como "manter a atual", ou seja, não é alteração.
     */
    private boolean formIsDirty() {
        if (serviceField == null || !formOpen) {
            return false;
        }
        if (editingEntry == null) {
            return formHasContent();
        }
        PasswordEntry e = editingEntry;
        if (!textEquals(serviceField.getText(), e.getService())) {
            return true;
        }
        if (!textEquals(accountField.getText(), e.getAccount())) {
            return true;
        }
        if (!textEquals(urlField.getText(), e.getUrl())) {
            return true;
        }
        if (!textEquals(notesField.getText(), e.getNotes())) {
            return true;
        }
        if (!PasswordEntry.parseTagInput(tagsField.getText()).equals(e.getTags())
                || favoriteCheck.isSelected() != e.isFavorite()
                || !formFields().equals(e.getFields())
                || !formTotp.equals(e.getTotp())) {
            return true;
        }
        if (!isBlank(passwordField.getText())) {
            return true;
        }
        if (upperCheck.isSelected() != e.isUseUpper()
                || lowerCheck.isSelected() != e.isUseLower()
                || numberCheck.isSelected() != e.isUseNumbers()
                || symbolCheck.isSelected() != e.isUseSymbols()) {
            return true;
        }
        int curLen;
        try {
            curLen = Integer.parseInt(lengthSpinner.getEditor().getText().trim());
        } catch (RuntimeException ex) {
            curLen = e.getLength();
        }
        return curLen != e.getLength();
    }

    /** Fecha o formulário sem salvar (limpa campos e sai do modo edição). */
    private void closeForm() {
        formOpen = false;
        editingEntry = null;
        clearFormFields();
    }

    /**
     * Chamado antes de qualquer coisa tirar o usuário de um formulário aberto
     * (clicar em outra credencial, "+ Nova credencial"). Sem alteração: fecha o
     * formulário e devolve true. Com alteração: pergunta salvar / descartar /
     * cancelar. Devolve true se pode prosseguir (formulário já fechado, e salvo
     * quando foi o caso); false se o usuário mandou continuar editando.
     */
    private boolean confirmLeaveForm() {
        return confirmLeaveForm(tr("form.switch.body"));
    }

    /** Mesma pergunta, com o texto do corpo adequado a quem chama (ex.: fechar a janela). */
    private boolean confirmLeaveForm(String body) {
        if (!formOpen) {
            return true;
        }
        if (!formIsDirty()) {
            closeForm();
            return true;
        }
        Alert a = new Alert(Alert.AlertType.CONFIRMATION);
        applyTheme(a.getDialogPane());
        a.setTitle(tr("form.switch.title"));
        a.setHeaderText(tr("form.switch.title"));
        a.setContentText(body);
        ButtonType save = new ButtonType(tr("form.switch.save"), ButtonBar.ButtonData.YES);
        ButtonType discard = new ButtonType(tr("form.switch.discard"), ButtonBar.ButtonData.NO);
        ButtonType cancel = new ButtonType(tr("form.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        a.getButtonTypes().setAll(save, discard, cancel);
        ButtonType choice = a.showAndWait().orElse(cancel);
        if (choice == save) {
            switchGuardActive = true;
            try {
                if (!onSave()) {
                    return false; // validação falhou: segue no formulário
                }
            } finally {
                switchGuardActive = false;
            }
            return true;
        }
        if (choice == discard) {
            closeForm();
            return true;
        }
        return false;
    }

    private void duplicateSelected() {
        PasswordEntry e = selectedEntry();
        if (e == null) {
            return;
        }
        if (serviceField == null) {
            initFormFields(); // o formulário é criado sob demanda (ver onEdit)
        }
        editingEntry = null;
        clearFormFields();
        serviceField.setText(e.getService());
        accountField.setText(e.getAccount());
        urlField.setText(e.getUrl());
        notesField.setText(e.getNotes());
        tagsField.setText(String.join(", ", e.getTags()));
        favoriteCheck.setSelected(e.isFavorite());
        setFormFields(e.getFields());
        formIsNote = e.isNote();
        formTotp = ""; // o 2FA é da CONTA original; a cópia não leva
        refreshFormTotp();
        upperCheck.setSelected(e.isUseUpper());
        lowerCheck.setSelected(e.isUseLower());
        numberCheck.setSelected(e.isUseNumbers());
        symbolCheck.setSelected(e.isUseSymbols());
        lengthSpinner.getValueFactory().setValue(e.getLength());
        formOpen = true;
        renderDetail(null);
        refreshVaultLayout();
    }

    /** Painel direito no modo NOVA CREDENCIAL / EDIÇÃO. */
    private Region buildCredentialForm() {
        if (serviceField == null) {
            initFormFields();
        }
        boolean editing = editingEntry != null;

        Label heading = new Label(formIsNote
                ? tr(editing ? "note.form.edit.title" : "note.form.new.title")
                : tr(editing ? "form.edit.title" : "form.new.title"));
        heading.getStyleClass().add("detail-title");
        notesField.setPrefRowCount(formIsNote ? 10 : 2);
        serviceField.setPromptText(tr(formIsNote ? "note.title.prompt" : "prompt.service"));
        notesField.setPromptText(tr(formIsNote ? "note.text.prompt" : "prompt.notes"));
        // Tipo (só ao criar): credencial ou nota segura. O que já foi digitado
        // nos campos em comum (nome, texto, etiquetas, campos) continua lá.
        HBox typeBar = null;
        if (!editing) {
            ToggleGroup typeGroup = new ToggleGroup();
            ToggleButton asLogin = new ToggleButton(tr("type.login"));
            ToggleButton asNote = new ToggleButton(tr("type.note"));
            for (ToggleButton tb : List.of(asLogin, asNote)) {
                tb.setToggleGroup(typeGroup);
                tb.getStyleClass().add("type-toggle");
            }
            asLogin.getStyleClass().add("type-toggle-left");
            asNote.getStyleClass().add("type-toggle-right");
            (formIsNote ? asNote : asLogin).setSelected(true);
            typeGroup.selectedToggleProperty().addListener((o, was, now) -> {
                if (now == null) {
                    was.setSelected(true); // sempre um dos dois marcado
                    return;
                }
                boolean note = now == asNote;
                if (note != formIsNote) {
                    formIsNote = note;
                    renderDetail(null);
                }
            });
            typeBar = new HBox(0, asLogin, asNote);
            typeBar.getStyleClass().add("type-bar");
        }

        GridPane grid = new GridPane();
        grid.setHgap(14);
        grid.setVgap(0);
        // Duas colunas de largura igual: "Serviço" e "Conta" dividem a mesma
        // linha (economiza uma linha inteira de altura, o que evita a barra de
        // rolagem na janela de 1280x720); o resto atravessa as duas.
        for (int i = 0; i < 2; i++) {
            ColumnConstraints fc = new ColumnConstraints();
            fc.setPercentWidth(50);
            fc.setHgrow(Priority.ALWAYS);
            grid.getColumnConstraints().add(fc);
        }
        int r = 0;
        if (formIsNote) {
            grid.add(fieldBlock(tr("note.title"), serviceField), 0, r++, 2, 1);
            grid.add(fieldBlock(tr("note.text"), notesField), 0, r++, 2, 1);
        } else {
        grid.add(fieldBlock(tr("service"), serviceField), 0, r);
        grid.add(fieldBlock(tr("account"), accountField), 1, r++);
        grid.add(fieldBlock(tr("password"), passwordRowNode()), 0, r++, 2, 1);
        grid.add(strengthRowNode(), 0, r++, 2, 1);
        grid.add(generationControlsNode(), 0, r++, 2, 1);
        grid.add(fieldBlock(tr("url"), urlField), 0, r++, 2, 1);
        if (UserPreferences.loadTotpEnabled()) {
            HBox totpBox = new HBox(10, formTotpStatus, formTotpAdd, formTotpRemove);
            totpBox.setAlignment(Pos.CENTER_LEFT);
            grid.add(fieldBlock(tr("totp.code"), totpBox), 0, r++, 2, 1);
        }
        }
        grid.add(fieldBlock(tr("tags"), tagsField), 0, r++, 2, 1);
        Button addField = new Button("+  " + tr("fields.add"));
        addField.getStyleClass().add("button-ghost");
        addField.setOnAction(a -> addFieldRow(new CustomField("", "", false), false).name.requestFocus());
        addField.disableProperty().bind(javafx.beans.binding.Bindings.size(customFieldsBox.getChildren())
                .greaterThanOrEqualTo(PasswordEntry.MAX_FIELDS));
        Label fieldsHelp = new Label(tr("fields.help"));
        fieldsHelp.setWrapText(true);
        fieldsHelp.getStyleClass().add("field-help");
        grid.add(fieldBlock(tr("fields.title"), new VBox(6, customFieldsBox, addField, fieldsHelp)), 0, r++, 2, 1);
        if (!formIsNote) {
            grid.add(fieldBlock(tr("notes"), notesField), 0, r++, 2, 1);
        }
        VBox favBlock = new VBox(favoriteCheck);
        favBlock.getStyleClass().add("field-block");
        grid.add(favBlock, 0, r++, 2, 1);

        Button save = new Button(tr(formIsNote ? "note.save" : "form.save"));
        save.getStyleClass().add("button-primary");
        save.setOnAction(e -> onSave());
        Button cancel = new Button(tr("form.cancel"));
        cancel.getStyleClass().add("button-ghost");
        cancel.setOnAction(e -> {
            formOpen = false;
            editingEntry = null;
            renderDetail(selectedEntry());
            refreshVaultLayout();
        });
        HBox buttons = new HBox(10, save, cancel);

        VBox body = new VBox(8, heading);
        if (typeBar != null) {
            body.getChildren().add(typeBar);
        }
        body.getChildren().addAll(grid, buttons);
        body.getStyleClass().add("detail-body");
        ScrollPane sp = new ScrollPane(body);
        sp.setFitToWidth(true);
        sp.getStyleClass().add("page-scroll");
        Platform.runLater(() -> serviceField.requestFocus());
        return sp;
    }

    private Region fieldBlock(String label, Node field) {
        Label l = new Label(label);
        l.getStyleClass().add("field-label");
        VBox b = new VBox(3, l, field);
        b.getStyleClass().add("field-block");
        return b;
    }

    // ------------------------------------------------------------------
    // Páginas secundárias da navegação.
    // ------------------------------------------------------------------

    /**
     * Página "Segurança", em duas abas:
     *
     *  - "Senhas e vazamentos": card principal com o RESULTADO da última
     *    verificação completa (estado, data, próxima ação e, se houver, as
     *    credenciais afetadas) + card lateral "Agendamento". "Verificar senhas"
     *    é o único botão primário da página. A explicação técnica fica
     *    recolhida em "Como sua privacidade é protegida".
     *  - "Acesso e recuperação": senha mestre e frase de recuperação. Sem
     *    frase configurada, o título da aba ganha um aviso.
     *
     * O resultado vem do resumo gravado DENTRO do cofre (ver
     * LeakCheckSummary), então data e resultado sempre andam juntos.
     */
    private Region buildSecurityPage() {
        // O TabPane padrão calcula a altura do conteúdo SEM saber a largura: um
        // texto que quebra em várias linhas ("Como sua privacidade é protegida")
        // recebia altura de uma linha só e sumia. Aqui ele declara que a altura
        // depende da largura (content bias) e mede a aba selecionada com a
        // largura de verdade — a VBox e a ScrollPane de fora passam a perguntar
        // a altura certa.
        TabPane tabs = new TabPane() {
            @Override
            public javafx.geometry.Orientation getContentBias() {
                return javafx.geometry.Orientation.HORIZONTAL;
            }

            @Override
            protected double computePrefHeight(double width) {
                double base = super.computePrefHeight(width);
                Tab sel = getSelectionModel().getSelectedItem();
                if (width <= 0 || sel == null || !(sel.getContent() instanceof Region content)) {
                    return base;
                }
                Node header = lookup(".tab-header-area");
                Node area = lookup(".tab-content-area");
                Insets areaInsets = area instanceof Region r ? r.getInsets() : Insets.EMPTY;
                double inner = width - snappedLeftInset() - snappedRightInset()
                        - areaInsets.getLeft() - areaInsets.getRight();
                double needed = snappedTopInset() + snappedBottomInset()
                        + (header == null ? 0 : header.prefHeight(-1))
                        + areaInsets.getTop() + areaInsets.getBottom()
                        + content.prefHeight(inner);
                return Math.max(base, needed);
            }
        };
        tabs.getStyleClass().add("security-tabs");
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);

        Tab leaks = new Tab(tr("security.tab.leaks"), buildLeaksTab());
        Tab access = new Tab(tr("security.tab.access"), buildAccessTab());
        if (storage != null && !storage.hasRecoveryPhrase()) {
            Label warn = new Label("⚠");
            warn.getStyleClass().add("tab-warning");
            access.setGraphic(warn);
            access.setTooltip(new Tooltip(tr("security.tab.access.warning")));
        }
        tabs.getTabs().addAll(leaks, access);
        // Gerar/remover a frase reconstrói a página: volta para a mesma aba.
        tabs.getSelectionModel().select(Math.min(securityTabIndex, 1));
        tabs.getSelectionModel().selectedIndexProperty().addListener((o, a, i) -> securityTabIndex = i.intValue());

        VBox box = pageBody();
        box.getStyleClass().add("security-page");
        box.getChildren().add(tabs);
        return box;
    }

    private Region buildLeaksTab() {
        // --- Card principal: resultado ---
        securityResultBox = new VBox(8);
        refreshSecurityResult();

        Button checkAll = new Button(tr("leakcheck.checkall"));
        checkAll.getStyleClass().add("button-primary");
        checkAll.setOnAction(e -> runLeakCheck(List.copyOf(entries)));
        // Desabilitado com a verificação desligada OU enquanto uma já roda —
        // sem isso, dois cliques disparavam duas varreduras em paralelo.
        checkAll.disableProperty().bind(Bindings.createBooleanBinding(
                () -> "never".equals(leakCheckMode.get()) || leakCheckRunning.get(),
                leakCheckMode, leakCheckRunning));

        VBox resultCard = new VBox(12, cardTitle(tr("leakcheck.card.title")), securityResultBox, new HBox(checkAll));
        resultCard.getStyleClass().addAll("detail-card", "security-card");

        // --- Card lateral: agendamento ---
        ComboBox<String> mode = new ComboBox<>();
        mode.getItems().addAll("never", "manual", "weekly", "monthly");
        mode.setConverter(new StringConverter<>() {
            @Override public String toString(String m) {
                return m == null ? "" : tr("leakcheck.mode." + m);
            }
            @Override public String fromString(String s) { return "never"; }
        });
        mode.setValue(leakCheckMode.get());
        mode.setMaxWidth(Double.MAX_VALUE);
        Label modeHelp = new Label(tr("leakcheck.schedule.help." + leakCheckMode.get()));
        modeHelp.setWrapText(true);
        modeHelp.getStyleClass().add("field-help");
        mode.valueProperty().addListener((o, a, v) -> {
            if (v != null) {
                UserPreferences.saveLeakCheckMode(v);
                leakCheckMode.set(v);
                modeHelp.setText(tr("leakcheck.schedule.help." + v));
                refreshSecurityResult(); // "próxima ação" depende do modo
            }
        });
        Label autosave = new Label(tr("leakcheck.schedule.autosave"));
        autosave.setWrapText(true);
        autosave.getStyleClass().add("security-autosave");

        VBox scheduleCard = new VBox(10, cardTitle(tr("leakcheck.schedule.title")), mode, modeHelp, autosave);
        scheduleCard.getStyleClass().addAll("detail-card", "security-card");

        // --- Privacidade: uma frase sempre visível + detalhe técnico recolhido ---
        Label privacyShort = new Label(tr("leakcheck.privacy.short"));
        privacyShort.setWrapText(true);
        privacyShort.getStyleClass().add("field-help");
        Label privacyLong = new Label(tr("leakcheck.explanation"));
        privacyLong.setWrapText(true);
        privacyLong.getStyleClass().addAll("field-help", "disclosure-body");
        privacyLong.setVisible(false);
        privacyLong.setManaged(false);
        // Botão "mostrar/ocultar" + texto na própria VBox, em vez de TitledPane:
        // o TitledPane calculava a altura do conteúdo para UMA linha (antes de
        // saber a largura) e, com o texto quebrando em duas, não mostrava nada.
        Button privacyToggle = new Button(tr("leakcheck.privacy.title"));
        privacyToggle.getStyleClass().add("disclosure");
        privacyToggle.setGraphic(disclosureArrow(false));
        privacyToggle.setOnAction(e -> {
            boolean open = !privacyLong.isVisible();
            privacyLong.setVisible(open);
            privacyLong.setManaged(open);
            privacyToggle.setGraphic(disclosureArrow(open));
            // A ScrollPane da página não refaz o layout sozinha quando o
            // conteúdo cresce: sem isto o texto aberto ficava espremido.
            for (javafx.scene.Parent p = privacyToggle.getParent(); p != null; p = p.getParent()) {
                if (p instanceof ScrollPane scroll) {
                    scroll.requestLayout();
                    if (scroll.getContent() instanceof javafx.scene.Parent c) {
                        c.requestLayout();
                    }
                }
            }
        });
        privacyToggle.setAccessibleRole(javafx.scene.AccessibleRole.TOGGLE_BUTTON);

        // --- Card "Precisam de atenção": vazadas, reutilizadas e fracas ---
        attentionBox = new VBox(14);
        refreshAttentionList();
        VBox attentionCard = new VBox(12, cardTitle(tr("attention.title")), attentionBox);
        attentionCard.getStyleClass().addAll("detail-card", "security-card");

        return new VBox(16, responsiveRow(resultCard, scheduleCard, 720), attentionCard,
                new VBox(8, privacyShort, new VBox(6, privacyToggle, privacyLong)));
    }

    /**
     * Lista "Precisam de atenção": três grupos, cada credencial clicável
     * (abre em Meu cofre).
     *   - Vazadas: do resumo da última verificação completa (LeakCheckSummary),
     *     gravado no cofre — continua aqui depois de reabrir o app;
     *   - Reutilizadas e fracas: calculadas na hora, sem internet (SecurityReport).
     */
    private void refreshAttentionList() {
        if (attentionBox == null) {
            return;
        }
        attentionBox.getChildren().clear();
        Optional<LeakCheckSummary> summary = storage == null ? Optional.empty() : storage.leakCheckSummary();
        List<PasswordEntry> pwned = summary.map(s -> entries.stream().filter(s::affects)
                .sorted(Comparator.comparing(e -> e.getService().toLowerCase(Locale.ROOT))).toList())
                .orElse(List.of());
        List<List<PasswordEntry>> reused = SecurityReport.reused(entries);
        List<PasswordEntry> weak = SecurityReport.weak(entries, strengthEvaluator);

        if (pwned.isEmpty() && reused.isEmpty() && weak.isEmpty()) {
            Label ok = new Label(summary.isPresent() ? tr("attention.none") : tr("attention.none.unchecked"));
            ok.setWrapText(true);
            ok.getStyleClass().add("field-help");
            attentionBox.getChildren().add(ok);
            return;
        }
        if (!pwned.isEmpty()) {
            attentionBox.getChildren().add(attentionGroup(tr("attention.pwned", pwned.size()),
                    tr("attention.pwned.help"), List.of(pwned)));
        }
        if (summary.isPresent() && summary.get().pwned() > pwned.size()) {
            Label gone = new Label(tr("leakcheck.affected.changed"));
            gone.setWrapText(true);
            gone.getStyleClass().add("field-help");
            attentionBox.getChildren().add(gone);
        }
        if (!reused.isEmpty()) {
            int count = reused.stream().mapToInt(List::size).sum();
            attentionBox.getChildren().add(attentionGroup(tr("attention.reused", count, reused.size()),
                    tr("attention.reused.help"), reused));
        }
        if (!weak.isEmpty()) {
            attentionBox.getChildren().add(attentionGroup(tr("attention.weak", weak.size()),
                    tr("attention.weak.help"), List.of(weak)));
        }
    }

    /** Um grupo da lista: título com contagem, explicação curta e as credenciais (subgrupos separados). */
    private Region attentionGroup(String title, String help, List<List<PasswordEntry>> groups) {
        Label t = new Label(title);
        t.getStyleClass().add("field-label");
        Label h = new Label(help);
        h.setWrapText(true);
        h.getStyleClass().add("field-help");
        VBox box = new VBox(4, t, h);
        for (int i = 0; i < groups.size(); i++) {
            VBox list = new VBox(2);
            groups.get(i).forEach(e -> list.getChildren().add(affectedRow(e)));
            if (groups.size() > 1) {
                Label same = new Label(tr("attention.reused.group", i + 1));
                same.getStyleClass().add("attention-subgroup");
                box.getChildren().add(same);
            }
            box.getChildren().add(list);
        }
        return box;
    }

    /** Setinha do "mostrar/ocultar": ▸ fechado, ▾ aberto. */
    private static Node disclosureArrow(boolean open) {
        javafx.scene.shape.Polygon p = open
                ? new javafx.scene.shape.Polygon(0, 0, 9, 0, 4.5, 6)
                : new javafx.scene.shape.Polygon(0, 0, 6, 4.5, 0, 9);
        p.getStyleClass().add("disclosure-arrow");
        return p;
    }

    private Region buildAccessTab() {
        // --- Senha mestre ---
        Label masterDesc = new Label(tr("security.master.desc"));
        masterDesc.setWrapText(true);
        Button change = new Button(tr("security.changepw.button"));
        change.getStyleClass().add("button-outline");
        change.setOnAction(e -> onChangeMasterPassword());
        VBox master = new VBox(10, cardTitle(tr("security.master.title")), masterDesc, new HBox(change));
        master.getStyleClass().addAll("detail-card", "security-card");

        // --- Frase de recuperação ---
        boolean hasPhrase = storage != null && storage.hasRecoveryPhrase();
        Label status = new Label(hasPhrase ? tr("security.recovery.status.on") : tr("security.recovery.status.off"));
        status.getStyleClass().add(hasPhrase ? "status-success" : "recovery-off");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox head = new HBox(10, cardTitle(tr("security.recovery.title")), spacer, status);
        head.setAlignment(Pos.CENTER_LEFT);

        Label recoveryDesc = new Label(tr("security.recovery.desc"));
        recoveryDesc.setWrapText(true);
        Button recoveryBtn;
        if (hasPhrase) {
            recoveryBtn = new Button(tr("security.recovery.manage"));
            recoveryBtn.getStyleClass().add("button-outline");
            recoveryBtn.setOnAction(e -> onManageRecovery());
        } else {
            recoveryBtn = new Button(tr("security.recovery.setup"));
            recoveryBtn.getStyleClass().add("button-primary");
            recoveryBtn.setOnAction(e -> onGenerateRecoveryPhrase());
        }
        VBox recovery = new VBox(10, head, recoveryDesc, new HBox(recoveryBtn));
        recovery.getStyleClass().addAll("detail-card", "security-card");

        VBox box = new VBox(16, master, recovery);
        box.getStyleClass().add("security-access");
        return box;
    }

    private Label cardTitle(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("security-card-title");
        return l;
    }

    /**
     * Dois cards lado a lado (o principal cresce, o lateral tem largura fixa)
     * que viram uma coluna quando a largura disponível cai abaixo do limite.
     */
    private Region responsiveRow(Region main, Region side, double breakpoint) {
        side.setPrefWidth(270);
        side.setMinWidth(230);
        HBox.setHgrow(main, Priority.ALWAYS);
        main.setMaxWidth(Double.MAX_VALUE);
        HBox row = new HBox(16);
        VBox column = new VBox(16);
        StackPane host = new StackPane(row);
        row.getChildren().setAll(main, side);
        host.widthProperty().addListener((o, a, w) -> {
            boolean narrow = w.doubleValue() < breakpoint;
            if (narrow && host.getChildren().get(0) == row) {
                row.getChildren().clear();
                side.setMaxWidth(Double.MAX_VALUE);
                column.getChildren().setAll(main, side);
                host.getChildren().setAll(column);
            } else if (!narrow && host.getChildren().get(0) == column) {
                column.getChildren().clear();
                side.setMaxWidth(Region.USE_PREF_SIZE);
                row.getChildren().setAll(main, side);
                host.getChildren().setAll(row);
            }
        });
        return host;
    }

    /**
     * Refaz o conteúdo do card "Última verificação": estado em destaque,
     * data e quantidade, próxima ação e — se houver vazamentos — a lista das
     * credenciais afetadas, cada uma abrindo a credencial em "Meu cofre".
     */
    private void refreshSecurityResult() {
        if (securityResultBox == null) {
            return;
        }
        Optional<LeakCheckSummary> found = storage == null ? Optional.empty() : storage.leakCheckSummary();
        Label state = new Label();
        state.setWrapText(true);
        Label detail = new Label();
        detail.setWrapText(true);
        detail.getStyleClass().add("field-help");
        Label next = new Label();
        next.setWrapText(true);
        next.getStyleClass().add("security-next");
        List<Node> extra = new ArrayList<>();

        if (leakCheckRunning.get()) {
            // Em andamento: "Verificando 12 de 40 senhas…", barra e Cancelar.
            state.textProperty().bind(Bindings.createStringBinding(
                    () -> tr("leakcheck.state.progress", leakProgressDone.get(), leakProgressTotal.get()),
                    leakProgressDone, leakProgressTotal));
            state.getStyleClass().add("security-state");
            ProgressBar bar = new ProgressBar();
            bar.progressProperty().bind(Bindings.createDoubleBinding(
                    () -> leakProgressTotal.get() == 0 ? 0 : (double) leakProgressDone.get() / leakProgressTotal.get(),
                    leakProgressDone, leakProgressTotal));
            bar.setMaxWidth(Double.MAX_VALUE);
            bar.getStyleClass().add("leak-progress");
            Button cancel = new Button(tr("leakcheck.cancel"));
            cancel.getStyleClass().add("button-secondary");
            cancel.setOnAction(e -> {
                leakCancelRequested.set(true);
                cancel.setDisable(true);
                cancel.setText(tr("leakcheck.cancelling"));
            });
            HBox.setHgrow(bar, Priority.ALWAYS);
            HBox row = new HBox(12, bar, cancel);
            row.setAlignment(Pos.CENTER_LEFT);
            extra.add(row);
            next.setText(tr("leakcheck.state.progress.note"));
        } else {
            if (leakLastFailedAt > 0) {
                // A última tentativa falhou: isso vem primeiro, e o resultado
                // que aparece embaixo é identificado como ANTERIOR.
                Label failed = new Label(tr("leakcheck.state.failed", formatDateTime(leakLastFailedAt)));
                failed.setWrapText(true);
                failed.getStyleClass().add("security-failed");
                securityResultBox.getChildren().setAll(failed);
            }
            if (found.isEmpty()) {
                state.setText(tr("leakcheck.state.none"));
                state.getStyleClass().add("security-state");
                next.setText("never".equals(leakCheckMode.get())
                        ? tr("leakcheck.state.off.next") : tr("leakcheck.state.none.next"));
            } else {
                LeakCheckSummary s = found.get();
                detail.setText((leakLastFailedAt > 0 ? tr("leakcheck.state.previous") + " " : "")
                        + tr(s.checked() == 1 ? "leakcheck.state.meta.one" : "leakcheck.state.meta.other",
                        s.checked(), formatDateTime(s.checkedAt())));
                if (!s.anyPwned()) {
                    state.setText(tr("leakcheck.state.clean"));
                    state.getStyleClass().add("security-state-ok");
                    next.setText(nextLeakCheckText(s));
                    Label note = new Label(tr("leakcheck.state.clean.note"));
                    note.setWrapText(true);
                    note.getStyleClass().add("field-help");
                    extra.add(note);
                } else {
                    state.setText(tr(s.pwned() == 1 ? "leakcheck.state.pwned.one" : "leakcheck.state.pwned.other",
                            s.pwned()));
                    state.getStyleClass().add("security-state-pwned");
                    next.setText(tr("leakcheck.state.pwned.next.list"));
                }
            }
        }
        boolean keepFailure = !leakCheckRunning.get() && leakLastFailedAt > 0;
        if (keepFailure) {
            securityResultBox.getChildren().add(state);
        } else {
            securityResultBox.getChildren().setAll(state);
        }
        if (!detail.getText().isEmpty()) {
            securityResultBox.getChildren().add(detail);
        }
        if (!next.getText().isEmpty()) {
            securityResultBox.getChildren().add(next);
        }
        securityResultBox.getChildren().addAll(extra);
        if (attentionBox != null && !leakCheckRunning.get()) {
            refreshAttentionList();
        }
    }

    /** Linha clicável (ícone + nome + conta) de uma credencial afetada. */
    private Button affectedRow(PasswordEntry e) {
        Label name = new Label(e.getService());
        name.getStyleClass().add("cell-name");
        VBox text = new VBox(1, name);
        if (!e.getAccount().isBlank()) {
            Label account = new Label(e.getAccount());
            account.getStyleClass().add("cell-account");
            text.getChildren().add(account);
        }
        HBox content = new HBox(10, avatarNode(e, "monogram"), text);
        content.setAlignment(Pos.CENTER_LEFT);
        Button row = new Button();
        row.setGraphic(content);
        row.getStyleClass().add("affected-row");
        row.setMaxWidth(Double.MAX_VALUE);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setAccessibleText(tr("leakcheck.affected.open", e.getService()));
        row.setOnAction(ev -> openInVault(e));
        return row;
    }

    /** Vai para "Meu cofre" com esta credencial selecionada e visível. */
    private void openInVault(PasswordEntry e) {
        showNav("vault");
        if (credentialList != null && entries.contains(e)) {
            credentialList.getSelectionModel().select(e);
            credentialList.scrollTo(e);
            credentialList.requestFocus();
        }
    }

    /** "Próxima ação" quando a última verificação não achou nada. */
    private String nextLeakCheckText(LeakCheckSummary s) {
        long days = switch (leakCheckMode.get()) {
            case "weekly" -> 7;
            case "monthly" -> 30;
            default -> 0;
        };
        if (days == 0) {
            return "never".equals(leakCheckMode.get())
                    ? tr("leakcheck.state.off.next") : tr("leakcheck.state.clean.next");
        }
        return tr("leakcheck.next.auto", formatDate(s.checkedAt() + java.time.Duration.ofDays(days).toMillis()));
    }

    private String formatDateTime(long epochMillis) {
        return java.time.LocalDateTime
                .ofInstant(java.time.Instant.ofEpochMilli(epochMillis), java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter
                        .ofLocalizedDateTime(java.time.format.FormatStyle.SHORT)
                        .withLocale(language));
    }

    private String formatDate(long epochMillis) {
        return java.time.LocalDate
                .ofInstant(java.time.Instant.ofEpochMilli(epochMillis), java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter
                        .ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
                        .withLocale(language));
    }

    /**
     * "Gerenciar recuperação…": as duas ações sobre uma frase JÁ configurada,
     * cada uma com a consequência escrita do lado. Este diálogo É a
     * confirmação — clicar numa das ações executa direto.
     */
    private void onManageRecovery() {
        if (storage == null || !storage.hasRecoveryPhrase()) {
            return;
        }
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(tr("security.recovery.manage.title"));
        dialog.setHeaderText(tr("security.recovery.manage.title"));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);

        String[] choice = {null};
        Button regenerate = new Button(tr("security.recovery.regenerate"));
        regenerate.getStyleClass().add("button-outline");
        regenerate.setOnAction(e -> {
            choice[0] = "regenerate";
            dialog.close();
        });
        Label regenerateDesc = new Label(tr("security.recovery.manage.regenerate.desc"));
        regenerateDesc.setWrapText(true);
        regenerateDesc.getStyleClass().add("field-help");

        Button remove = new Button(tr("security.recovery.remove"));
        remove.getStyleClass().add("button-danger-outline");
        remove.setOnAction(e -> {
            choice[0] = "remove";
            dialog.close();
        });
        Label removeDesc = new Label(tr("security.recovery.manage.remove.desc"));
        removeDesc.setWrapText(true);
        removeDesc.getStyleClass().add("field-help");

        VBox content = new VBox(14,
                new VBox(6, regenerate, regenerateDesc),
                new Separator(),
                new VBox(6, remove, removeDesc));
        content.setPrefWidth(420);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().getButtonTypes().add(
                new ButtonType(tr("button.close"), ButtonBar.ButtonData.CANCEL_CLOSE));
        dialog.showAndWait();

        if ("regenerate".equals(choice[0])) {
            onGenerateRecoveryPhrase();
        } else if ("remove".equals(choice[0])) {
            try {
                storage.removeRecoveryPhrase();
                notifyAutoBackupAfterAccessChange();
            } catch (java.io.UncheckedIOException ex) {
                AppLog.plain("falha ao remover a frase de recuperação", ex);
                showError(tr("security.recovery.failed"));
            }
            showNav("security");
        }
    }

    /** Gera (ou REgera, substituindo a anterior) a frase de recuperação do cofre atual. */
    private void onGenerateRecoveryPhrase() {
        if (storage == null) {
            return;
        }
        List<String> phrase;
        try {
            phrase = storage.generateRecoveryPhrase();
        } catch (java.io.UncheckedIOException ex) {
            AppLog.plain("falha ao gravar a frase de recuperação", ex);
            showError(tr("security.recovery.failed"));
            return;
        }
        showRecoveryPhraseScreen(phrase);
        notifyAutoBackupAfterAccessChange();
        showNav("security"); // reconstroi a página pra refletir o novo estado
    }

    /**
     * Depois de mudar QUEM abre o cofre (senha mestre trocada, frase gerada
     * de novo ou removida): se o backup automático está ligado, cria já uma
     * cópia nova — que abre com o acesso atual. As cópias anteriores da pasta
     * continuam abrindo com o acesso de antes (senha e frase da época).
     * Devolve o texto para mostrar ("" se o recurso está desligado).
     */
    private String autoBackupAfterAccessChange() {
        Path folder = UserPreferences.loadAutoBackupDir();
        if (storage == null || folder == null) {
            return "";
        }
        long now = System.currentTimeMillis();
        try {
            AutoBackup.Result r = AutoBackup.runIfNeeded(storage, folder, now, true);
            UserPreferences.saveLastBackupAt(now);
            UserPreferences.clearAutoBackupFailure();
            return tr("access.change.auto.done", r.file().getFileName().toString());
        } catch (PasswordStorage.BackupNotRecordedException e) {
            UserPreferences.saveLastBackupAt(now);
            return tr("access.change.auto.done", e.record().fileName());
        } catch (IOException | RuntimeException e) {
            AppLog.plain("cópia automática depois de mudar o acesso falhou", e);
            BackupFailure.Reason reason = e instanceof IOException io
                    ? BackupFailure.classify(io, folder.resolve("x.rvkv")) : BackupFailure.Reason.OTHER;
            UserPreferences.saveAutoBackupFailure(now, reason.name());
            return tr("access.change.auto.failed", tr("autobackup.reason." + reason.name().toLowerCase(Locale.ROOT)));
        }
    }

    /** Mesma coisa, mostrando o resultado numa janela (frase gerada/removida). */
    private void notifyAutoBackupAfterAccessChange() {
        String note = autoBackupAfterAccessChange();
        if (!note.isEmpty()) {
            showInfo(tr("access.change.auto.header"), note);
        }
    }

    /** Estado do backup do cofre ABERTO, a partir do que dá para saber com certeza. */
    private enum BackupState { NONE, CHANGED, UP_TO_DATE, UNKNOWN }

    /**
     * Página "Backups": cartão principal (backup do cofre, com o estado real),
     * cartão de restaurar e, abaixo e mais discreta, a seção de migração.
     *
     * O estado vem do registro gravado DENTRO do cofre (BackupRecord): por
     * isso acompanha o cofre certo depois de restaurar ou redefinir. Sem
     * registro, mas com uma data antiga em settings.properties (backups feitos
     * antes desta versão), o app diz que não consegue confirmar — nunca
     * presume que está em dia.
     */
    private Region buildBackupPage() {
        VBox box = pageBody();
        box.getStyleClass().add("backup-page");
        box.getChildren().addAll(buildBackupMainCard(), buildAutoBackupCard(), buildRestoreCard(), buildMigrationSection());
        return box;
    }

    private Region buildBackupMainCard() {
        Optional<BackupRecord> record = storage == null ? Optional.empty() : storage.backupRecord();
        long legacyAt = UserPreferences.loadLastBackupAt();
        BackupState state = record.isPresent()
                ? (storage.changedSince(record.get()) ? BackupState.CHANGED : BackupState.UP_TO_DATE)
                : (legacyAt > 0 ? BackupState.UNKNOWN : BackupState.NONE);

        Label title = new Label(tr("backup.card.title"));
        title.getStyleClass().add("backup-card-title");
        javafx.scene.shape.Circle dot = new javafx.scene.shape.Circle(4);
        dot.getStyleClass().addAll("backup-dot", "backup-dot-" + state.name().toLowerCase(Locale.ROOT));
        Label status = new Label(tr("backup.state." + state.name().toLowerCase(Locale.ROOT)));
        status.setWrapText(true);
        status.getStyleClass().add("backup-status");
        HBox statusRow = new HBox(8, dot, status);
        statusRow.setAlignment(Pos.CENTER_LEFT);
        VBox heading = new VBox(4, title, statusRow);

        Button create = new Button(tr("backup.create"));
        create.getStyleClass().add("button-primary");
        create.setMinWidth(Region.USE_PREF_SIZE);
        create.setOnAction(e -> onBackup());

        VBox card = new VBox(12, actionRow(AppIcons.FILE, heading, create));
        card.getStyleClass().addAll("detail-card", "backup-card", "backup-card-main");

        GridPane facts = new GridPane();
        facts.setHgap(18);
        facts.setVgap(6);
        facts.getStyleClass().add("backup-facts");
        if (record.isPresent()) {
            addBackupFact(facts, 0, tr("backup.fact.created"), formatDateTime(record.get().createdAt()));
            addBackupFact(facts, 1, tr("backup.fact.file"), record.get().fileName());
        } else if (state == BackupState.UNKNOWN) {
            addBackupFact(facts, 0, tr("backup.fact.legacy"), formatDateTime(legacyAt));
        }
        if (!facts.getChildren().isEmpty()) {
            card.getChildren().add(facts);
        }
        if (state == BackupState.UNKNOWN) {
            card.getChildren().add(backupNote(tr("backup.state.unknown.note")));
        }
        Region rule = new Region();
        rule.getStyleClass().add("backup-rule");
        card.getChildren().addAll(rule, backupNote(tr("backup.hint.offsite")));
        if (record.isPresent()) {
            card.getChildren().add(backupNote(tr("backup.hint.not.monitored")));
        }
        return card;
    }

    /**
     * Cartão "Backup automático": desligado até a pessoa escolher uma pasta.
     * Ligado, mostra a pasta e a regra (ao bloquear/fechar, se mudou; 10
     * cópias). Uma falha registrada (ver runAutoBackup) aparece aqui.
     */
    private Region buildAutoBackupCard() {
        Path folder = UserPreferences.loadAutoBackupDir();
        long failedAt = UserPreferences.loadAutoBackupFailedAt();
        boolean failed = folder != null && failedAt > 0;

        Label title = new Label(tr("autobackup.title"));
        title.getStyleClass().add("backup-card-title-secondary");
        javafx.scene.shape.Circle dot = new javafx.scene.shape.Circle(4);
        dot.getStyleClass().addAll("backup-dot",
                folder == null ? "backup-dot-none" : failed ? "backup-dot-changed" : "backup-dot-up_to_date");
        Label status = new Label(folder == null ? tr("autobackup.state.off")
                : failed ? tr("autobackup.state.failed", formatDateTime(failedAt), autoBackupReasonText())
                : tr("autobackup.state.on", AutoBackup.KEEP));
        status.setWrapText(true);
        status.getStyleClass().add("backup-status");
        HBox statusRow = new HBox(8, dot, status);
        statusRow.setAlignment(Pos.TOP_LEFT);
        VBox texts = new VBox(4, title, statusRow);
        if (folder != null) {
            Label path = new Label(folder.toString());
            path.setWrapText(true);
            path.getStyleClass().add("detail-value");
            texts.getChildren().add(path);
        }
        Label desc = new Label(tr("autobackup.desc", AutoBackup.KEEP));
        desc.setWrapText(true);
        desc.getStyleClass().add("backup-desc");
        texts.getChildren().add(desc);

        Button choose = new Button(tr(folder == null ? "autobackup.choose" : "autobackup.change"));
        choose.getStyleClass().add("button-secondary");
        choose.setMinWidth(Region.USE_PREF_SIZE);
        choose.setOnAction(e -> onChooseAutoBackupFolder());
        VBox card = new VBox(actionRow(AppIcons.FILE, texts, choose));
        if (folder != null) {
            Button open = new Button(tr("backup.created.open.folder"));
            open.getStyleClass().add("button-ghost");
            open.setOnAction(e -> {
                try {
                    java.awt.Desktop.getDesktop().open(folder.toFile());
                } catch (IOException | RuntimeException ex) {
                    AppLog.plain("falha ao abrir a pasta do backup automático", ex);
                    setStatus(tr("backup.created.open.failed"), false);
                }
            });
            Button off = new Button(tr("autobackup.turn.off"));
            off.getStyleClass().add("button-ghost");
            off.setOnAction(e -> {
                UserPreferences.saveAutoBackupDir(null);
                refreshBackupPageIfShown();
                setStatus(tr("autobackup.turned.off"), true);
            });
            HBox extra = new HBox(4, open, off);
            extra.setPadding(new Insets(2, 0, 0, 26));
            card.getChildren().add(extra);
        }
        card.getStyleClass().addAll("detail-card", "backup-card");
        return card;
    }

    private String autoBackupReasonText() {
        String saved = UserPreferences.loadAutoBackupFailedReason();
        BackupFailure.Reason reason;
        try {
            reason = BackupFailure.Reason.valueOf(saved);
        } catch (IllegalArgumentException e) {
            reason = BackupFailure.Reason.OTHER;
        }
        return tr("autobackup.reason." + reason.name().toLowerCase(Locale.ROOT));
    }

    /**
     * Escolher (ou trocar) a pasta do backup automático. Pede a senha mestre
     * antes, como o backup manual: mandar cópias do cofre para uma pasta é
     * exatamente o que alguém com o app aberto e sem supervisão faria. Confere
     * que dá para gravar e já cria a primeira cópia, para a pessoa ver que
     * funciona.
     */
    private void onChooseAutoBackupFolder() {
        if (!askMasterPassword()) {
            return;
        }
        javafx.stage.DirectoryChooser chooser = new javafx.stage.DirectoryChooser();
        chooser.setTitle(tr("autobackup.chooser.title"));
        Path current = UserPreferences.loadAutoBackupDir();
        if (current != null && Files.isDirectory(current)) {
            chooser.setInitialDirectory(current.toFile());
        }
        File chosen = chooser.showDialog(primaryStage);
        if (chosen == null) {
            return;
        }
        Path folder = chosen.toPath();
        long now = System.currentTimeMillis();
        try {
            AutoBackup.checkWritable(folder);
            AutoBackup.Result r = AutoBackup.runIfNeeded(storage, folder, now, true);
            UserPreferences.saveAutoBackupDir(folder);
            UserPreferences.saveLastBackupAt(now);
            refreshBackupPageIfShown();
            setStatus(tr("autobackup.turned.on", r.file().getFileName().toString()), true);
        } catch (PasswordStorage.BackupNotRecordedException e) {
            UserPreferences.saveAutoBackupDir(folder); // a cópia existe e confere
            refreshBackupPageIfShown();
            showBackupCreated(e.record() == null ? folder : folder.resolve(e.record().fileName()), true);
        } catch (IOException e) {
            // Não liga: uma pasta que já falhou na primeira cópia só daria
            // uma falsa sensação de proteção.
            AppLog.plain("pasta do backup automático recusada", e);
            showError(backupFailureText(e, folder.resolve("x.rvkv")));
        }
    }

    private Region buildRestoreCard() {
        Label title = new Label(tr("restore.card.title"));
        title.getStyleClass().add("backup-card-title-secondary");
        Label desc = new Label(tr("restore.card.desc"));
        desc.setWrapText(true);
        desc.getStyleClass().add("backup-desc");
        Button restore = new Button(tr("restore.card.action"));
        restore.getStyleClass().add("button-secondary");
        restore.setMinWidth(Region.USE_PREF_SIZE);
        restore.setOnAction(e -> onRestoreBackup());
        // Conferir um backup antigo SEM restaurar: abre e lê tudo, não grava nada.
        Button verify = new Button(tr("verify.card.action"));
        verify.getStyleClass().add("button-ghost");
        verify.setOnAction(e -> onVerifyBackup());
        HBox verifyRow = new HBox(verify);
        // 26 = recuo do texto (ícone + espaço) menos o padding interno do botão
        verifyRow.setPadding(new Insets(2, 0, 0, 26));
        VBox card = new VBox(actionRow(AppIcons.RESTORE, new VBox(4, title, desc), restore), verifyRow);
        card.getStyleClass().addAll("detail-card", "backup-card");
        return card;
    }

    private Region buildMigrationSection() {
        Label section = new Label(tr("backup.section.migration"));
        section.getStyleClass().add("backup-section-label");
        Region line = new Region();
        line.getStyleClass().add("backup-rule");
        HBox.setHgrow(line, Priority.ALWAYS);
        HBox header = new HBox(12, section, line);
        header.setAlignment(Pos.CENTER_LEFT);

        Label title = new Label(tr("import.card.title"));
        title.getStyleClass().add("backup-card-title-secondary");
        Label desc = new Label(tr("import.card.desc"));
        desc.setWrapText(true);
        desc.getStyleClass().add("backup-desc");
        Button importBtn = new Button(tr("import.card.action"));
        importBtn.getStyleClass().add("button-secondary");
        importBtn.setMinWidth(Region.USE_PREF_SIZE);
        importBtn.setOnAction(e -> onImport());
        Region row = actionRow(AppIcons.SWAP, new VBox(4, title, desc), importBtn);
        row.getStyleClass().add("backup-migration-row");

        Label exTitle = new Label(tr("export.card.title"));
        exTitle.getStyleClass().add("backup-card-title-secondary");
        Label exDesc = new Label(tr("export.card.desc"));
        exDesc.setWrapText(true);
        exDesc.getStyleClass().add("backup-desc");
        Button exportBtn = new Button(tr("export.card.action"));
        exportBtn.getStyleClass().add("button-secondary");
        exportBtn.setMinWidth(Region.USE_PREF_SIZE);
        exportBtn.setDisable(entries.isEmpty());
        exportBtn.setOnAction(e -> onExportCsv());
        Region exRow = actionRow(AppIcons.FILE, new VBox(4, exTitle, exDesc), exportBtn);
        exRow.getStyleClass().add("backup-migration-row");
        VBox box = new VBox(10, header, row, exRow);
        box.getStyleClass().add("backup-migration");
        return box;
    }

    /**
     * "Exportar CSV": aviso de que o arquivo sai SEM criptografia (com uma
     * caixa "Entendo" que precisa ser marcada), senha mestre, local do
     * arquivo — e, depois de gravar, a oferta de apagar o arquivo com
     * segurança (SecureDelete) quando a pessoa terminar de usá-lo.
     */
    private void onExportCsv() {
        if (entries.isEmpty()) {
            return;
        }
        Alert warn = new Alert(Alert.AlertType.WARNING);
        warn.setTitle(tr("export.warn.title"));
        warn.setHeaderText(tr("export.warn.header"));
        Label body = new Label(tr("export.warn.content"));
        body.setWrapText(true);
        CheckBox understood = new CheckBox(tr("export.warn.check"));
        understood.setWrapText(true);
        VBox content = new VBox(12, body, understood);
        content.setPrefWidth(460);
        warn.getDialogPane().setContent(content);
        applyTheme(warn.getDialogPane());
        loadDialogIcon(warn);
        ButtonType go = new ButtonType(tr("export.warn.continue"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        warn.getButtonTypes().setAll(cancel, go);
        Button goBtn = (Button) warn.getDialogPane().lookupButton(go);
        goBtn.setDefaultButton(false);
        ((Button) warn.getDialogPane().lookupButton(cancel)).setDefaultButton(true);
        goBtn.disableProperty().bind(understood.selectedProperty().not());
        if (warn.showAndWait().orElse(cancel) != go) {
            return;
        }
        if (!askMasterPassword()) {
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle(tr("export.chooser.title"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(tr("import.chooser.filter"), "*.csv"));
        chooser.setInitialFileName("revolkov-export-"
                + java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE) + ".csv");
        File file = chooser.showSaveDialog(primaryStage);
        if (file == null) {
            return;
        }
        Path target = file.toPath();
        List<PasswordEntry> snapshot = new ArrayList<>(entries);
        try {
            Files.write(target, CsvExporter.toCsvBytes(snapshot));
        } catch (IOException | RuntimeException e) {
            AppLog.plain("falha ao gravar a exportação CSV", e);
            showError(tr("export.error", String.valueOf(e.getMessage())));
            return;
        }
        AppLog.plain("exportação CSV gravada: " + snapshot.size() + " credenciais");
        setStatus(tr("export.done.status", snapshot.size()), true);
        offerSecureDelete(target, snapshot.size());
    }

    private void offerSecureDelete(Path file, int count) {
        Alert done = new Alert(Alert.AlertType.INFORMATION);
        done.setTitle(tr("export.done.title"));
        done.setHeaderText(tr(count == 1 ? "export.done.header.one" : "export.done.header.other", count));
        setWrappingContent(done, tr("export.done.content", file.toString()));
        applyTheme(done.getDialogPane());
        loadDialogIcon(done);
        ButtonType shred = new ButtonType(tr("export.shred"), ButtonBar.ButtonData.OTHER);
        ButtonType keep = new ButtonType(tr("export.keep"), ButtonBar.ButtonData.OK_DONE);
        done.getButtonTypes().setAll(shred, keep);
        if (done.showAndWait().orElse(keep) != shred) {
            setStatus(tr("export.kept.status"), false);
            return;
        }
        try {
            SecureDelete.overwriteAndDelete(file);
            setStatus(tr("export.shredded"), true);
        } catch (IOException | RuntimeException e) {
            AppLog.plain("falha ao apagar com segurança a exportação CSV", e);
            showError(tr("export.shred.error", String.valueOf(e.getMessage())));
        }
    }

    private static void addBackupFact(GridPane grid, int row, String label, String value) {
        Label l = new Label(label);
        l.getStyleClass().add("detail-field-label");
        Label v = new Label(value);
        v.getStyleClass().add("detail-value");
        v.setWrapText(true);
        grid.add(l, 0, row);
        grid.add(v, 1, row);
    }

    private static Label backupNote(String text) {
        Label l = new Label(text);
        l.setWrapText(true);
        l.getStyleClass().add("field-help");
        return l;
    }

    /**
     * Linha "ícone + textos à esquerda, ação à direita". Em largura pequena a
     * ação desce para baixo do texto, em vez de espremer ou passar por cima.
     */
    private Region actionRow(String iconPath, Region texts, Button action) {
        Node icon = AppIcons.icon(iconPath, 26, "app-icon-large");
        StackPane iconBox = new StackPane(icon);
        iconBox.getStyleClass().add("backup-icon");
        iconBox.setMinWidth(Region.USE_PREF_SIZE);
        texts.setMinWidth(0);
        HBox.setHgrow(texts, Priority.ALWAYS);
        HBox left = new HBox(14, iconBox, texts);
        left.setAlignment(Pos.TOP_LEFT);
        HBox.setHgrow(left, Priority.ALWAYS);
        left.setMinWidth(0);

        HBox wide = new HBox(16);
        wide.setAlignment(Pos.CENTER_LEFT);
        VBox narrow = new VBox(12);
        StackPane host = new StackPane();
        Runnable place = () -> {
            boolean small = host.getWidth() > 0 && host.getWidth() < 560;
            if (small && !narrow.getChildren().contains(left)) {
                wide.getChildren().clear();
                HBox actionBox = new HBox(action);
                actionBox.setPadding(new Insets(0, 0, 0, 40));
                narrow.getChildren().setAll(left, actionBox);
                host.getChildren().setAll(narrow);
            } else if (!small && !wide.getChildren().contains(left)) {
                narrow.getChildren().clear();
                wide.getChildren().setAll(left, action);
                host.getChildren().setAll(wide);
            }
        };
        wide.getChildren().setAll(left, action);
        host.getChildren().setAll(wide);
        host.widthProperty().addListener((o, a, b) -> place.run());
        return host;
    }

    private Region buildSettingsPage() {
        VBox box = pageBody();
        box.setStyle("-fx-max-width: 460px;");

        // Tema: dois rádios em vez de um botão "alternar". Assim o estado atual
        // fica visível (qual está marcado) e não só a ação de trocar.
        ToggleGroup themeGroup = new ToggleGroup();
        RadioButton themeLight = new RadioButton(tr("settings.theme.light"));
        RadioButton themeDark = new RadioButton(tr("settings.theme.dark"));
        themeLight.setToggleGroup(themeGroup);
        themeDark.setToggleGroup(themeGroup);
        themeLight.setUserData(Boolean.FALSE);
        themeDark.setUserData(Boolean.TRUE);
        (darkMode ? themeDark : themeLight).setSelected(true);
        themeGroup.selectedToggleProperty().addListener((o, a, sel) -> {
            if (sel == null) {
                return;
            }
            boolean wantDark = Boolean.TRUE.equals(sel.getUserData());
            if (wantDark != darkMode) {
                darkMode = wantDark;
                applyTheme(scene);
                UserPreferences.saveDarkMode(darkMode);
            }
        });
        VBox themeBox = new VBox(6, themeLight, themeDark);

        ComboBox<String> lang = new ComboBox<>();
        lang.getItems().addAll("Português", "English", "Español");
        lang.setValue(language.getLanguage().equals("en") ? "English"
                : language.getLanguage().equals("es") ? "Español" : "Português");
        lang.setOnAction(e -> changeLanguage(lang.getValue().equals("English") ? "en"
                : lang.getValue().equals("Español") ? "es" : "pt"));

        // Bloqueio automático por inatividade.
        int[] options = {0, 1, 5, 15, 30, 60};
        ComboBox<Integer> autolock = new ComboBox<>();
        for (int o : options) {
            autolock.getItems().add(o);
        }
        autolock.setConverter(new StringConverter<>() {
            @Override public String toString(Integer m) {
                return m == null || m == 0 ? tr("autolock.off") : tr("autolock.minutes", m);
            }
            @Override public Integer fromString(String s) { return 0; }
        });
        int cur = UserPreferences.loadAutoLockMinutes();
        autolock.setValue(autolock.getItems().contains(cur) ? cur : 5);
        autolock.valueProperty().addListener((o, a, v) -> {
            if (v != null) {
                UserPreferences.saveAutoLockMinutes(v);
                armIdleLock();
            }
        });
        Label autolockHelp = new Label(tr("settings.autolock.help"));
        autolockHelp.setWrapText(true);
        autolockHelp.getStyleClass().add("field-help");

        // Prazo para a senha copiada sair da área de transferência.
        ComboBox<Integer> clipboardDelay = new ComboBox<>();
        clipboardDelay.getItems().addAll(ClipboardGuard.DELAY_OPTIONS_SECONDS);
        clipboardDelay.setConverter(new StringConverter<>() {
            @Override public String toString(Integer s) {
                return s == null ? "" : clipboardDelayText(s);
            }
            @Override public Integer fromString(String s) { return ClipboardGuard.DEFAULT_DELAY_SECONDS; }
        });
        clipboardDelay.setValue(UserPreferences.loadClipboardClearSeconds());
        clipboardDelay.valueProperty().addListener((o, a, v) -> {
            if (v != null) {
                UserPreferences.saveClipboardClearSeconds(v); // vale a partir da próxima cópia
            }
        });
        Label clipboardHelp = new Label(tr("settings.clipboard.help"));
        clipboardHelp.setWrapText(true);
        clipboardHelp.getStyleClass().add("field-help");

        // Mostrar/ocultar a conta (e-mail) embaixo de cada nome na lista.
        CheckBox showAccount = new CheckBox(tr("settings.list.showaccount"));
        showAccount.setSelected(showAccountInList);
        showAccount.selectedProperty().addListener((o, a, on) -> {
            showAccountInList = on;
            UserPreferences.saveShowAccountInList(on);
            if (credentialList != null) {
                credentialList.refresh(); // refaz as linhas já existentes
            }
        });
        Label showAccountHelp = new Label(tr("settings.list.showaccount.help"));
        showAccountHelp.setWrapText(true);
        showAccountHelp.getStyleClass().add("field-help");

        box.getChildren().addAll(
                fieldBlock(tr("settings.theme"), themeBox),
                fieldBlock(tr("settings.language"), lang),
                fieldBlock(tr("settings.autolock"), new VBox(6, autolock, autolockHelp)),
                fieldBlock(tr("settings.clipboard"), new VBox(6, clipboardDelay, clipboardHelp)),
                fieldBlock(tr("settings.list"), new VBox(6, showAccount, showAccountHelp)),
                fieldBlock(tr("totp.title"), buildTotpSettings()));
        return box;
    }

    /** Configurações → "Códigos 2FA": ligar/desligar + apagar todos. */
    private Region buildTotpSettings() {
        CheckBox enabled = new CheckBox(tr("settings.totp.enabled"));
        enabled.setWrapText(true);
        enabled.setSelected(UserPreferences.loadTotpEnabled());
        long stored = entries.stream().filter(PasswordEntry::hasTotp).count();
        Label help = new Label(tr("settings.totp.help"));
        help.setWrapText(true);
        help.getStyleClass().add("field-help");
        Label storedNote = new Label(tr(stored == 1 ? "settings.totp.stored.one" : "settings.totp.stored.other", stored));
        storedNote.setWrapText(true);
        storedNote.getStyleClass().add("field-help");
        Button clearAll = new Button(tr("settings.totp.clear"));
        clearAll.getStyleClass().add("button-secondary");
        clearAll.setDisable(stored == 0);
        clearAll.setOnAction(a -> onClearAllTotp());
        enabled.selectedProperty().addListener((o, a, on) -> {
            UserPreferences.saveTotpEnabled(on);
            setStatus(tr(on ? "settings.totp.on" : "settings.totp.off"), true);
        });
        return new VBox(6, enabled, help, storedNote, clearAll);
    }

    private Region buildHelpPage() {
        VBox box = pageBody();

        Label about = new Label(tr("about.content"));
        about.setWrapText(true);

        box.getChildren().addAll(
                fieldBlock(APP_NAME, about),
                fieldBlock(tr("menu.shortcuts"), buildShortcutsGrid()));
        return box;
    }

    /** Grade "tecla — ação" reutilizada na página de Ajuda e no popup de F1. */
    private Region buildShortcutsGrid() {
        GridPane grid = new GridPane();
        grid.setHgap(14);
        grid.setVgap(7);
        ColumnConstraints keyCol = new ColumnConstraints();
        keyCol.setMinWidth(88);
        grid.getColumnConstraints().add(keyCol);
        int r = 0;
        r = addShortcutGroup(grid, r, tr("shortcuts.group.general"));
        r = addShortcut(grid, r, "Ctrl + F", tr("shortcuts.general.search"));
        r = addShortcut(grid, r, "Ctrl + N", tr("shortcuts.general.new"));
        r = addShortcut(grid, r, "Ctrl + L", tr("nav.lock"));
        r = addShortcut(grid, r, "F1", tr("shortcuts.general.help"));
        r = addShortcutGroup(grid, r, tr("shortcuts.group.form"));
        r = addShortcut(grid, r, "Enter", tr("shortcuts.form.enter"));
        r = addShortcutGroup(grid, r, tr("shortcuts.group.list"));
        r = addShortcut(grid, r, "Delete", tr("shortcuts.list.delete"));
        r = addShortcutGroup(grid, r, tr("shortcuts.group.dialogs"));
        addShortcut(grid, r, "Enter", tr("shortcuts.dialogs.enter"));
        return grid;
    }

    private VBox pageBody() {
        VBox b = new VBox(12);
        b.getStyleClass().add("page-body");
        return b;
    }

    /**
     * "Bloquear cofre": limpa a chave e as credenciais da memória e volta para
     * a tela de desbloqueio. Se o usuário cancelar o desbloqueio, o app fecha.
     */
    /**
     * Bloqueio pedido pela pessoa (botão ou Ctrl+L): com uma edição não salva,
     * pergunta antes (salvar / descartar / cancelar) — quem pediu está ali e
     * pode decidir. O bloqueio AUTOMÁTICO não pergunta (ver lockVault).
     */
    private void lockVaultManually() {
        if (!confirmLeaveForm(tr("form.lock.body"))) {
            return; // cancelou: continua editando, nada bloqueado
        }
        lockVault();
    }

    private void lockVault() {
        if (idleTick != null) {
            idleTick.stop();
        }
        // Bloqueio automático com edição não salva: o bloqueio de segurança
        // não espera ninguém, então a edição é descartada — e a pessoa é
        // avisada ao desbloquear, em vez de descobrir sozinha que sumiu.
        boolean discardedEdit = formOpen && formIsDirty();
        // Antes de largar o cofre: backup automático do que já está SALVO
        // (a edição em aberto não entra — ela nem foi gravada no cofre).
        runAutoBackup();
        // Tudo o que é visível ou copiável sai ANTES do diálogo de desbloqueio
        // abrir: a janela principal continua atrás dele, e um formulário
        // aberto mostraria a senha digitada para quem chegasse ao computador.
        // (O que estava sendo digitado e não foi salvo se perde — é o preço de
        // bloquear; salvar sem a pessoa pedir seria pior.)
        clearFormFields();
        editingEntry = null;
        formOpen = false;
        clearClipboardIfOurs();
        leakCheckSession.invalidate(); // resultado que chegar depois é descartado
        leakCancelRequested.set(true); // e a consulta em andamento para logo
        leakCheckRunning.set(false);
        showNotice(null);
        storage = null;
        entries.clear();
        revealedEntries.clear();
        historyOpenFor = null;
        historyRevealedFor = null;
        fieldsRevealedFor = null;
        stopTotpTicker();
        leakCounts.clear();
        leakCheckedAtThisSession = 0;
        leakLastAttemptFailed = false;
        leakLastFailedAt = 0;
        showLockedView();
        if (unlockExistingVault() && storage != null) {
            entries.setAll(storage.loadAll());
            // O mesmo aviso da abertura: desbloquear de novo também pode cair
            // no vault.bak se o vault.dat tiver se danificado nesse meio-tempo.
            warnIfOpenedFromBackup();
            if (discardedEdit) {
                showInfo(tr("lock.discarded.header"), tr("lock.discarded.body"));
            }
            // Na prática já deve ter sido resolvido no primeiro desbloqueio
            // desta execução (ver setUpVault) — chamado de novo aqui só por
            // segurança; o próprio método não faz nada se já foi oferecida.
            offerRecoveryPhraseRetrofitIfNeeded();
            showNav("vault");
            armIdleLock(); // re-inicia a contagem de inatividade
        } else {
            Platform.exit();
        }
    }

    /**
     * Aviso de avaliação encerrada. Se existe um cofre nesta máquina, oferece
     * "Salvar backup dos meus dados"; devolve true se a pessoa escolheu isso.
     */
    private boolean showTrialExpired() {
        boolean hasVault = PasswordStorage.vaultExists();
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle(APP_NAME);
        alert.setHeaderText(tr("trial.expired.header"));
        setWrappingContent(alert, tr("trial.expired.content")
                + (hasVault ? "\n\n" + tr("trial.expired.export.hint") : ""));
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        ButtonType export = new ButtonType(tr("trial.expired.export"), ButtonBar.ButtonData.OK_DONE);
        ButtonType close = new ButtonType(tr("button.close"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(hasVault ? List.of(export, close) : List.of(close));
        return hasVault && alert.showAndWait().orElse(close) == export;
    }

    /**
     * Saída dos dados num build de avaliação vencido: senha mestre (com o
     * mesmo UnlockThrottle do desbloqueio normal) e um backup conferido
     * (createBackup). Pode tentar outro local se o primeiro falhar. O cofre
     * aberto aqui nunca chega a nenhuma tela de credenciais.
     */
    private void exportAfterTrialExpired() {
        UnlockThrottle throttle = new UnlockThrottle();
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(APP_NAME);
        dialog.setHeaderText(tr("trial.export.unlock.header"));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);
        PasswordField field = new PasswordField();
        field.setPromptText(tr("prompt.master"));
        Label error = new Label();
        error.setWrapText(true);
        error.setMaxWidth(380);
        error.getStyleClass().add("error-label");
        dialog.getDialogPane().setContent(new VBox(10, field, error));
        ButtonType okType = new ButtonType(tr("button.open"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);
        Node okButton = dialog.getDialogPane().lookupButton(okType);
        field.setOnAction(e -> ((Button) okButton).fire());
        PasswordStorage[] opened = {null};
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            if (throttle.isBlocked()) {
                error.setText(tr("error.locked", UnlockThrottle.formatSeconds(throttle.remainingBlockSeconds())));
                event.consume();
                return;
            }
            char[] typed = field.getText().toCharArray();
            try {
                opened[0] = PasswordStorage.unlock(typed);
                throttle.registerSuccess();
            } catch (VaultCrypto.WrongPasswordException e) {
                long blocked = throttle.registerFailure();
                error.setText(blocked > 0
                        ? tr("error.locked", UnlockThrottle.formatSeconds(blocked))
                        : tr("error.master.wrong.attempts", throttle.remainingAttempts()));
                field.clear();
                event.consume();
            } catch (PasswordStorage.VaultFileException e) {
                AppLog.vault("cofre não abriu para a cópia de saída do build vencido", e);
                error.setText(vaultFileErrorText(e));
                event.consume();
            } finally {
                java.util.Arrays.fill(typed, '\0');
            }
        });
        if (dialog.showAndWait().orElse(cancelType) != okType || opened[0] == null) {
            return;
        }
        storage = opened[0];
        try {
            while (true) {
                FileChooser chooser = new FileChooser();
                chooser.setTitle(tr("backup.chooser.title"));
                chooser.getExtensionFilters().add(
                        new FileChooser.ExtensionFilter(tr("backup.chooser.filter"), "*.rvkv"));
                chooser.setInitialFileName("revolkov-vault-" + LocalDate.now() + ".rvkv");
                File destino = chooser.showSaveDialog(null);
                if (destino == null) {
                    return; // desistiu: fecha sem salvar
                }
                Path file = destino.toPath();
                try {
                    storage.createBackup(file, System.currentTimeMillis());
                    showBackupCreated(file, false);
                    showInfo(tr("trial.export.done.header"), tr("trial.export.done.body"));
                    return;
                } catch (PasswordStorage.BackupNotRecordedException e) {
                    showBackupCreated(file, true); // o arquivo existe e confere
                    showInfo(tr("trial.export.done.header"), tr("trial.export.done.body"));
                    return;
                } catch (IOException e) {
                    AppLog.plain("falha ao criar a cópia de saída do build vencido", e);
                    showError(backupFailureText(e, file)); // e tenta outro local
                }
            }
        } finally {
            storage = null;
        }
    }

    /**
     * O vault.dat não abriu e o cofre veio do vault.bak (cópia da gravação
     * anterior): avisa que a última alteração pode faltar. Usado na abertura
     * do app e em todo desbloqueio depois de um bloqueio.
     */
    private void warnIfOpenedFromBackup() {
        if (storage != null && storage.wasOpenedFromBackup()) {
            AppLog.plain("vault.dat não abriu; cofre aberto a partir do vault.bak");
            showWarning(tr("vault.from.backup.header"), tr("vault.from.backup.content"));
        }
    }

    /** Vista vazia mostrada atrás do diálogo de desbloqueio (nada do cofre à vista). */
    private void showLockedView() {
        if (pageHost == null) {
            return;
        }
        navButtons.forEach((k, b) -> b.pseudoClassStateChanged(NAV_ACTIVE, false));
        primaryAction.setVisible(false);
        pageTitle.setText(tr("lock.view.title"));
        pageSubtitle.setText("");
        Label hint = new Label("🔒  " + tr("lock.view.hint"));
        hint.getStyleClass().add("empty-hint");
        StackPane empty = new StackPane(hint);
        empty.getStyleClass().add("detail-area");
        pageHost.setCenter(empty);
    }


    /** Popup de atalhos disparado por F1 (a mesma grade também vive na Ajuda). */
    private void onShortcuts() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(tr("shortcuts.title"));
        dialog.setHeaderText(tr("shortcuts.header"));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);
        dialog.getDialogPane().setContent(buildShortcutsGrid());
        dialog.getDialogPane().getButtonTypes().add(
                new ButtonType(tr("button.close"), ButtonBar.ButtonData.CANCEL_CLOSE));
        dialog.showAndWait();
    }

    private int addShortcutGroup(GridPane grid, int row, String title) {
        Label label = new Label(title);
        label.getStyleClass().add("shortcuts-group");
        GridPane.setColumnSpan(label, 2);
        if (row > 0) {
            GridPane.setMargin(label, new Insets(12, 0, 2, 0));
        }
        grid.add(label, 0, row);
        return row + 1;
    }

    private int addShortcut(GridPane grid, int row, String keys, String description) {
        Label key = new Label(keys);
        key.getStyleClass().add("kbd");
        GridPane.setValignment(key, javafx.geometry.VPos.TOP);
        Label desc = new Label(description);
        desc.setWrapText(true);
        desc.setMaxWidth(340);
        grid.add(key, 0, row);
        grid.add(desc, 1, row);
        return row + 1;
    }


    /**
     * Roda a verificação de vazamentos para as credenciais dadas, numa thread
     * separada — a consulta é uma ou mais chamadas de rede e não pode travar a
     * interface. Deduplica por senha: cada senha distinta é consultada uma vez.
     * O resultado vai para a barra de status (nada de popup) e, como resumo
     * (ver LeakCheckSummary), para dentro do cofre — só se a varredura
     * terminar sem erro de rede. A página Segurança mostra esse resumo.
     */
    private void runLeakCheck(List<PasswordEntry> all) {
        List<PasswordEntry> toCheck = all.stream().filter(x -> !x.isNote()).toList(); // nota não tem senha
        if (toCheck.isEmpty()) {
            setStatus(tr("leakcheck.empty"), false);
            return;
        }
        // Uma por vez; o ingresso diz se o resultado ainda vale quando chegar
        // (bloquear o cofre no meio invalida — ver lockVault).
        long ticket = leakCheckSession.tryStart();
        if (ticket == LeakCheckSession.NONE) {
            setStatus(tr("leakcheck.running"), false);
            return;
        }
        // senha distinta -> credenciais que a usam (cada senha é consultada uma vez)
        Map<String, List<PasswordEntry>> byPassword = toCheck.stream()
                .collect(Collectors.groupingBy(PasswordEntry::getPassword));
        leakCancelRequested.set(false);
        leakProgressDone.set(0);
        leakProgressTotal.set(byPassword.size());
        leakCheckRunning.set(true);
        refreshSecurityResult();
        boolean single = toCheck.size() == 1;
        String singleService = single ? toCheck.get(0).getService() : null;
        setStatus(tr("leakcheck.running"), false);

        Thread worker = new Thread(() -> {

            List<String> pwnedServices = new ArrayList<>();
            Map<PasswordEntry, Long> results = new IdentityHashMap<>();
            long lastPrevalence = 0;
            try {
                int done = 0;
                for (Map.Entry<String, List<PasswordEntry>> pwGroup : byPassword.entrySet()) {
                    if (leakCancelRequested.get()) {
                        // Cancelado: nada parcial é gravado nem mostrado como
                        // resultado — o resumo anterior continua valendo.
                        Platform.runLater(() -> {
                            if (finishLeakCheck(ticket)) {
                                setStatus(tr("leakcheck.cancelled"), false);
                                refreshSecurityResult();
                            }
                        });
                        return;
                    }
                    long count = pwnedPasswordsClient.prevalence(pwGroup.getKey());
                    int progress = ++done;
                    Platform.runLater(() -> leakProgressDone.set(progress));
                    for (PasswordEntry e : pwGroup.getValue()) {
                        results.put(e, count);
                    }
                    if (count > 0) {
                        pwGroup.getValue().forEach(e -> pwnedServices.add(e.getService()));
                        lastPrevalence = count;
                    }
                }
            } catch (IOException | RuntimeException ex) {
                // Sem internet, API fora do ar, timeout: informa e sai sem
                // gravar o instante — a próxima abertura tenta de novo.
                // (RuntimeException também: senão "Verificar agora" ficaria
                // desabilitado para sempre nesta sessão.)
                // Tratado como "vault": a exceção pode vir da desserialização
                // da resposta da HIBP, cujo corpo está ligado a hash de senha,
                // então só o TIPO da exceção e as frames nossas vão para o log.
                AppLog.vault("verificação de vazamentos falhou", ex);
                Platform.runLater(() -> {
                    if (finishLeakCheck(ticket)) {
                        leakLastAttemptFailed = true;
                        leakLastFailedAt = System.currentTimeMillis();
                        // Faixa persistente (não a barra de 8 s): a falha precisa
                        // ser vista, senão parece que a verificação nem rodou.
                        showNotice(tr("leakcheck.failed.notice", formatDateTime(leakLastFailedAt)));
                        refreshSecurityResult();
                        if (!formOpen && selectedEntry() != null && "vault".equals(currentNav)) {
                            renderDetail(selectedEntry());
                        }
                    }
                });
                return;
            }

            long checkedAt = System.currentTimeMillis();
            List<PasswordEntry> pwnedEntries = toCheck.stream().filter(e -> results.get(e) > 0).toList();

            List<String> pwned = pwnedServices.stream().distinct().toList();
            long prevalence = lastPrevalence;
            int checkedCount = toCheck.size();
            Platform.runLater(() -> {
                if (!finishLeakCheck(ticket)) {
                    return; // o cofre foi bloqueado no meio: resultado de outra sessão
                }
                leakCounts.putAll(results);
                leakCheckedAtThisSession = checkedAt;
                if (leakLastAttemptFailed && noticeText != null
                        && noticeText.equals(tr("leakcheck.failed.notice", formatDateTime(leakLastFailedAt)))) {
                    showNotice(null); // a falha anterior foi resolvida
                }
                leakLastAttemptFailed = false;
                leakLastFailedAt = 0;
                if (!formOpen && selectedEntry() != null && results.containsKey(selectedEntry())) {
                    renderDetail(selectedEntry());
                }
                boolean pwnedFound = !pwned.isEmpty();
                String msg;
                if (!pwnedFound) {
                    msg = single ? tr("leakcheck.result.one.clean", singleService)
                            : tr("leakcheck.result.clean", checkedCount);
                } else if (single) {
                    msg = tr("leakcheck.result.one.found", singleService, prevalence);
                } else {
                    msg = tr("leakcheck.result.found", pwned.size(), String.join(", ", pwned));
                }
                setStatus(msg, !pwnedFound);
                // Mesma sessão (o ingresso confirmou), então storage é o cofre
                // que foi verificado. Falhar aqui não perde nada importante:
                // o resultado já está na barra e nos detalhes de cada credencial.
                try {
                    storage.saveLeakCheckSummary(LeakCheckSummary.of(checkedAt, checkedCount, pwnedEntries));
                } catch (IOException | RuntimeException ex) {
                    AppLog.plain("falha ao gravar o resumo da verificação de vazamentos", ex);
                }
                refreshSecurityResult();
            });
        }, "leak-check");
        worker.setDaemon(true);
        worker.start();
    }

    /** Fecha a verificação do ingresso; true = aplicar o resultado (mesma sessão). */
    private boolean finishLeakCheck(long ticket) {
        boolean current = leakCheckSession.finish(ticket);
        leakCheckRunning.set(leakCheckSession.isRunning());
        return current;
    }

    private String tr(String key) {
        return messages.getString(key);
    }

    /**
     * Mesma coisa que tr(), mas para textos com "buracos" a preencher, escritos
     * como {0}, {1}... no messages_XX.properties. Exemplo:
     *
     *     status.revealed=Senha revelada para {0}.
     *     tr("status.revealed", "Netflix")  ->  "Senha revelada para Netflix."
     *
     * Isso existe porque frase traduzida nao pode ser montada com
     * "pedaco" + valor + "pedaco": cada idioma coloca as palavras numa ordem
     * diferente, e so a frase inteira no arquivo de traducao permite reordenar.
     */
    private String tr(String key, Object... args) {
        // Com o Locale do app (não o do sistema): números saem "24.000.000"
        // em português/espanhol e "24,000,000" em inglês.
        // Apóstrofo no texto ("It's", "Couldn't") é literal: o MessageFormat o
        // trata como início de trecho entre aspas — sumia, e um {0} depois dele
        // aparecia cru na tela. Dobrar ('') faz o MessageFormat escrever um só.
        return new MessageFormat(messages.getString(key).replace("'", "''"), language).format(args);
    }

    private void changeLanguage(String code) {
        language = Locale.of(code);
        messages = ResourceBundle.getBundle("messages", language);
        // Grava a escolha em disco na hora, e não ao fechar o app: se a janela
        // for fechada pelo X ou o processo morrer, a preferência já está salva.
        UserPreferences.saveLanguage(code);
        showInterface(scene.getWidth(), scene.getHeight());
    }

    // Tamanhos de ícone que o Windows pode pedir dependendo do contexto
    // (barra de título, barra de tarefas, Alt+Tab, atalho na área de trabalho...).
    private static final int[] ICON_SIZES = {16, 24, 32, 48, 64, 128, 256};

    /**
     * Carrega todos os tamanhos de ícone disponíveis e entrega pro Stage.
     * O sistema operacional escolhe sozinho qual tamanho usar em cada lugar.
     */
    private void loadIcon(Stage stage) {
        for (int size : ICON_SIZES) {
            // getResourceAsStream lê um arquivo que foi empacotado dentro do
            // próprio .jar (fica em src/main/resources durante o desenvolvimento).
            try (InputStream iconStream = getClass().getResourceAsStream("/icons/icon-" + size + ".png")) {
                if (iconStream != null) {
                    stage.getIcons().add(new Image(iconStream));
                }
            } catch (Exception e) {
                // ícone opcional; segue sem ele se não existir
                AppLog.fine("falha ao carregar o ícone de " + size + "px", e);
            }
        }
    }

    /**
     * Mesma coisa que loadIcon(), mas para janelas de Dialog/Alert.
     *
     * Dialog e Alert abrem sua PRÓPRIA janela do sistema operacional (não é a
     * mesma Stage principal), então o ícone não "herda" sozinho — sem isso, a
     * barra de título do diálogo mostra o ícone genérico do Java.
     *
     * getDialogPane().getScene() força a criação da Scene (normalmente só
     * aconteceria quando o diálogo fosse exibido), e é dela que conseguimos a
     * Stage de verdade para chamar getIcons(). Por isso isso só funciona
     * DEPOIS que o diálogo já tem título/conteúdo definidos, e ANTES do
     * showAndWait().
     */
    private void loadDialogIcon(Dialog<?> dialog) {
        Stage stage = (Stage) dialog.getDialogPane().getScene().getWindow();
        loadIcon(stage);
    }





    /**
     * Monta o formulário de cima: campos de Serviço/Conta/Senha, checkboxes
     * de geração, tamanho da senha, e os botões de ação (Gerar, Salvar, etc.).
     */
    /**
     * Cria (uma única vez) os controles do formulário de credencial. Eles são
     * reaproveitados tanto no painel de edição do cofre quanto na página do
     * gerador, então vivem como campos da classe e não dentro de um layout.
     */
    private void initFormFields() {
        serviceField = new TextField();
        serviceField.setPromptText(tr("prompt.service"));
        serviceField.setMaxWidth(Double.MAX_VALUE);
        serviceField.focusedProperty().addListener((obs, was, is) -> {
            if (!is && !formIsNote) {
                loadPreferencesForService(serviceField.getText());
            }
        });

        accountField = new TextField();
        accountField.setPromptText(tr("prompt.account"));
        accountField.setMaxWidth(Double.MAX_VALUE);

        // Enter percorre Serviço -> Conta -> Senha; no campo de senha, salva.
        serviceField.setOnAction(e -> accountField.requestFocus());
        accountField.setOnAction(e -> (passwordVisible ? passwordField : passwordMask).requestFocus());

        passwordField = new TextField();
        passwordField.setPromptText(tr("prompt.password"));
        passwordField.setMaxWidth(Double.MAX_VALUE);
        passwordField.setOnAction(e -> onSave());

        passwordMask = new PasswordField();
        passwordMask.setPromptText(tr("prompt.password"));
        passwordMask.setMaxWidth(Double.MAX_VALUE);
        passwordMask.textProperty().bindBidirectional(passwordField.textProperty());
        passwordMask.setOnAction(e -> onSave());

        togglePasswordBtn = new Button();
        togglePasswordBtn.getStyleClass().add("button-eye");
        togglePasswordBtn.setOnAction(e -> togglePasswordVisibility());
        setPasswordVisible(false);

        strengthBar = new ProgressBar(0);
        strengthBar.setMaxWidth(Double.MAX_VALUE);
        strengthLabel = new Label();
        strengthLabel.setMinWidth(90);
        passwordField.textProperty().addListener((obs, o, n) -> updateStrengthIndicator(n));
        updateStrengthIndicator("");

        urlField = new TextField();
        urlField.setPromptText(tr("prompt.url"));
        urlField.setMaxWidth(Double.MAX_VALUE);
        urlField.setOnAction(e -> onSave());

        tagsField = new TextField();
        tagsField.setPromptText(tr("prompt.tags"));
        tagsField.setMaxWidth(Double.MAX_VALUE);
        tagsField.setOnAction(e -> onSave());
        favoriteCheck = new CheckBox(tr("form.favorite"));
        customFieldsBox = new VBox(6);
        customFieldsBox.getStyleClass().add("custom-fields-box");
        formTotpStatus = new Label();
        formTotpStatus.getStyleClass().add("field-help");
        formTotpStatus.setMinWidth(0);
        HBox.setHgrow(formTotpStatus, Priority.ALWAYS);
        formTotpStatus.setMaxWidth(Double.MAX_VALUE);
        formTotpAdd = new Button();
        formTotpAdd.getStyleClass().add("button-secondary");
        formTotpAdd.setMinWidth(Region.USE_PREF_SIZE);
        formTotpAdd.setOnAction(a -> onAddTotp());
        formTotpRemove = new Button(tr("totp.form.remove"));
        formTotpRemove.getStyleClass().add("button-ghost");
        formTotpRemove.setMinWidth(Region.USE_PREF_SIZE);
        formTotpRemove.setOnAction(a -> {
            formTotp = "";
            refreshFormTotp();
        });
        refreshFormTotp();

        notesField = new TextArea();
        notesField.setPromptText(tr("prompt.notes"));
        notesField.setWrapText(true);
        notesField.setPrefRowCount(2);
        notesField.setMaxWidth(Double.MAX_VALUE);

        upperCheck = new CheckBox(tr("uppercase"));
        lowerCheck = new CheckBox(tr("lowercase"));
        numberCheck = new CheckBox(tr("numbers"));
        symbolCheck = new CheckBox(tr("symbols"));
        upperCheck.setSelected(true);
        lowerCheck.setSelected(true);
        numberCheck.setSelected(true);
        symbolCheck.setSelected(true);

        lengthSpinner = new Spinner<>(4, 64, 14);
        lengthSpinner.setEditable(true);

        excludeAmbiguousCheck = new CheckBox(tr("generator.exclude.ambiguous"));
        excludeAmbiguousCheck.setTooltip(new Tooltip(tr("generator.exclude.ambiguous.tip")));
        excludeAmbiguousCheck.setSelected(UserPreferences.loadGeneratorExcludeAmbiguous());
        excludeAmbiguousCheck.selectedProperty().addListener((o, a, v) -> UserPreferences.saveGeneratorExcludeAmbiguous(v));

        passphraseCheck = new CheckBox(tr("generator.passphrase"));
        passphraseCheck.setTooltip(new Tooltip(tr("generator.passphrase.tip")));
        passphraseCheck.setSelected(UserPreferences.loadGeneratorPassphrase());
        passphraseCheck.selectedProperty().addListener((o, a, v) -> {
            UserPreferences.saveGeneratorPassphrase(v);
            generatorModeApplier.run();
        });

        wordsSpinner = new Spinner<>(PasswordGenerator.MIN_WORDS, PasswordGenerator.MAX_WORDS,
                UserPreferences.loadGeneratorWords());
        wordsSpinner.setPrefWidth(70);
        wordsSpinner.valueProperty().addListener((o, a, v) -> {
            if (v != null) {
                UserPreferences.saveGeneratorWords(v);
            }
        });
    }

    /** Campo de senha (texto/máscara empilhados) + olho + "Gerar senha". */
    private Region passwordRowNode() {
        StackPane stack = new StackPane(passwordField, passwordMask);
        HBox.setHgrow(stack, Priority.ALWAYS);
        Button gen = new Button(tr("generate"));
        gen.getStyleClass().add("button-outline");
        gen.setOnAction(e -> onGenerate());
        return new HBox(6, stack, togglePasswordBtn, gen);
    }

    /** Barra + rótulo "Força estimada". */
    private Region strengthRowNode() {
        Label caption = new Label(tr("strength.label"));
        caption.getStyleClass().add("field-label");
        HBox.setHgrow(strengthBar, Priority.ALWAYS);
        HBox bar = new HBox(10, caption, strengthBar, strengthLabel);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("field-block");
        return bar;
    }

    /**
     * Opções de geração sempre visíveis (tipos de caractere + tamanho), mais
     * "sem ambíguos" e o modo frase-senha. No modo frase-senha, o tamanho dá
     * lugar ao número de palavras; Maiúsculas/Números continuam valendo
     * (palavras com inicial maiúscula / um algarismo no fim).
     */
    private Region generationControlsNode() {
        HBox lengthBox = new HBox(8, new Label(tr("length")), lengthSpinner);
        lengthBox.setAlignment(Pos.CENTER_LEFT);
        HBox wordsBox = new HBox(8, new Label(tr("generator.words")), wordsSpinner);
        wordsBox.setAlignment(Pos.CENTER_LEFT);
        // FlowPane: tudo numa linha quando cabe, e quebra pra segunda linha só
        // se a janela ficar estreita — em vez de forçar largura mínima.
        FlowPane options = new FlowPane(16, 6, upperCheck, lowerCheck, numberCheck, symbolCheck, lengthBox);
        options.setAlignment(Pos.CENTER_LEFT);
        FlowPane extras = new FlowPane(16, 6, excludeAmbiguousCheck, passphraseCheck, wordsBox);
        extras.setAlignment(Pos.CENTER_LEFT);

        generatorModeApplier = () -> {
            boolean phrase = passphraseCheck.isSelected();
            lengthBox.setVisible(!phrase);
            lengthBox.setManaged(!phrase);
            wordsBox.setVisible(phrase);
            wordsBox.setManaged(phrase);
            lowerCheck.setDisable(phrase);
            symbolCheck.setDisable(phrase);
            excludeAmbiguousCheck.setDisable(phrase);
        };
        generatorModeApplier.run();
        return fieldBlock(tr("options.generation"), new VBox(6, options, extras));
    }

    /**
     * Alterna entre mostrar a senha em texto puro (passwordField visível) ou
     * mascarada (passwordMask visível). Só um dos dois fica visível por vez.
     * "managed(false)" tira o nó do cálculo de layout também, não só da tela
     * — sem isso, o campo invisível ainda ocuparia espaço "fantasma".
     */
    private void setPasswordVisible(boolean visible) {
        passwordVisible = visible;
        passwordField.setVisible(visible);
        passwordField.setManaged(visible);
        passwordMask.setVisible(!visible);
        passwordMask.setManaged(!visible);
        if (togglePasswordBtn != null) {
            togglePasswordBtn.setText(visible ? "🙈" : "👁");
            togglePasswordBtn.setTooltip(new Tooltip(tr(visible ? "hide" : "reveal")));
        }
    }

    private void togglePasswordVisibility() {
        setPasswordVisible(!passwordVisible);
    }

    /**
     * Pede pro avaliador de força calcular o resultado e atualiza a barra
     * (cor + preenchimento) e o texto ("Fraca", "Forte"...) na tela.
     */
    private void updateStrengthIndicator(String password) {
        PasswordStrengthEvaluator.Result result = strengthEvaluator.evaluate(password);
        strengthBar.setProgress(result.fraction());
        // -fx-accent controla a cor de preenchimento padrão de uma ProgressBar.
        strengthBar.setStyle("-fx-accent: " + result.color() + ";");
        strengthLabel.setText(strengthLevelText(result.level()));
        strengthLabel.setStyle("-fx-text-fill: " + result.color() + ";");
    }

    /** Rótulo traduzido de um nível do PasswordStrengthEvaluator ("" para campo vazio). */
    private String strengthLevelText(PasswordStrengthEvaluator.Level level) {
        return switch (level) {
            case NONE -> "";
            case VERY_WEAK -> tr("strength.very_weak");
            case WEAK -> tr("strength.weak");
            case FAIR -> tr("strength.fair");
            case STRONG -> tr("strength.strong");
            case VERY_STRONG -> tr("strength.very_strong");
        };
    }

    /**
     * Monta a parte de baixo da tela: campo de busca, tabela de credenciais
     * salvas e os botões de ação (Editar / Ver senha / Excluir).
     */

    // ------------------------------------------------------------------
    // A partir daqui: métodos "on..." — o que acontece quando o usuário
    // clica em cada botão. Essa é a LÓGICA do app.
    // ------------------------------------------------------------------

    /** Botão "Gerar senha": pede uma senha nova pro PasswordGenerator, seguindo as opções marcadas. */
    private int normalizedPasswordLength() {
        String text = lengthSpinner.getEditor().getText();
        int length = 14;
        try {
            if (text != null && !text.isBlank()) {
                length = Integer.parseInt(text.trim());
            }
        } catch (NumberFormatException ignored) {
            // A value typed manually may be incomplete while the user is editing it.
        }
        length = Math.max(4, Math.min(64, length));
        lengthSpinner.getValueFactory().setValue(length);
        return length;
    }

    private void onGenerate() {
        try {
            String password = passphraseCheck.isSelected()
                    ? generator.generatePassphrase(wordsSpinner.getValue(),
                            upperCheck.isSelected(), numberCheck.isSelected())
                    : generator.generate(
                            normalizedPasswordLength(),
                            upperCheck.isSelected(),
                            lowerCheck.isSelected(),
                            numberCheck.isSelected(),
                            symbolCheck.isSelected(),
                            excludeAmbiguousCheck.isSelected());
            passwordField.setText(password);
            setPasswordVisible(true); // mostra a senha recém-gerada, pro usuário conferir
            setStatus(tr("status.generated"), true);
        } catch (IllegalArgumentException ex) {
            // O PasswordGenerator lança essa exceção se nenhuma caixinha
            // estiver marcada (não dá pra gerar senha sem nenhum tipo de caractere).
            // A mensagem da exceção está fixa em português, então mostramos a
            // versão traduzida daqui em vez de ex.getMessage(). O outro motivo
            // possível (tamanho <= 0) não chega aqui: normalizedPasswordLength()
            // já limita o valor entre 4 e 64 antes de gerar.
            showError(tr("error.no.charset"));
        }
    }

    /**
     * Botão "Salvar": cria (ou atualiza, se estiver editando) uma credencial
     * e grava tudo de novo no arquivo .txt.
     */
    private boolean onSave() {
        if (formIsNote) {
            return saveNote();
        }
        String service = serviceField.getText();
        String account = accountField.getText();
        String typedPassword = passwordField.getText();

        if (service == null || service.isBlank() || account == null || account.isBlank()) {
            showError(tr("error.fill.fields"));
            return false;
        }

        // Decide qual senha usar:
        // - Se está editando e o campo de senha ficou em branco, mantém a senha antiga.
        // - Se não está editando, o campo de senha é obrigatório.
        // - Caso contrário, usa o que foi digitado/gerado.
        String finalPassword;
        if (editingEntry != null && (typedPassword == null || typedPassword.isBlank())) {
            finalPassword = editingEntry.getPassword();
        } else if (typedPassword == null || typedPassword.isBlank()) {
            showError(tr("error.need.password"));
            return false;
        } else {
            finalPassword = typedPassword;
        }

        String url = urlField.getText() == null ? "" : urlField.getText().strip();
        String notes = notesField.getText() == null ? "" : notesField.getText().strip();

        // PasswordEntry não tem "setters" (é um objeto praticamente imutável),
        // então pra "editar" uma credencial a gente na verdade cria um objeto
        // NOVO com os dados atualizados e substitui o antigo na lista.
        PasswordEntry draft = new PasswordEntry(
                service.trim(), account.trim(), finalPassword,
                url, notes,
                upperCheck.isSelected(), lowerCheck.isSelected(),
                numberCheck.isSelected(), symbolCheck.isSelected(),
                normalizedPasswordLength())
                .withTags(PasswordEntry.parseTagInput(tagsField.getText()))
                .withFavorite(favoriteCheck.isSelected())
                .withFields(formFields())
                // Recurso 2FA desligado: o formulário não mostra o campo, então
                // a edição mantém o código que já estava salvo (sem apagar nada).
                .withTotp(UserPreferences.loadTotpEnabled() ? formTotp
                        : editingEntry != null ? editingEntry.getTotp() : "");
        // Identidade (formato v3): edição mantém o identificador e a data de
        // criação da credencial editada; credencial nova ganha os seus agora.
        long now = System.currentTimeMillis();
        PasswordEntry newEntry = editingEntry != null ? draft.editedFrom(editingEntry, now) : draft.asNew(now);

        // Voltar para uma senha que esta credencial JÁ usou desfaz a troca —
        // se a antiga foi trocada por ter vazado, ela continua comprometida.
        if (editingEntry != null && !finalPassword.equals(editingEntry.getPassword())
                && editingEntry.usedBefore(finalPassword) && !confirmReusePrevious(editingEntry.getService())) {
            return false; // formulário continua aberto
        }

        PasswordEntry previousEntry = editingEntry; // null = credencial nova
        // As mudanças são montadas numa CÓPIA da lista; `entries` (o que a
        // tela mostra) só muda depois que o cofre foi gravado com sucesso.
        List<PasswordEntry> replaced = new ArrayList<>();
        if (editingEntry != null) {
            // Estamos editando: substitui o objeto antigo específico da lista.
            replaced.add(editingEntry);
        } else {
            // Credencial nova com o mesmo serviço+conta de uma já existente
            // (digitada de novo, ou vinda de "Duplicar"): pergunta antes —
            // substituir em silêncio apagaria a senha antiga sem aviso.
            List<PasswordEntry> sameKey = entries.stream()
                    .filter(existing -> existing.getService().equalsIgnoreCase(service.trim())
                            && existing.getAccount().equalsIgnoreCase(account.trim()))
                    .toList();
            if (!sameKey.isEmpty()) {
                DuplicateChoice choice = askDuplicateOnSave(service.trim(), account.trim());
                if (choice == DuplicateChoice.CANCEL) {
                    return false; // formulário continua aberto, nada foi alterado
                }
                if (choice == DuplicateChoice.EDIT_EXISTING) {
                    // Passa a EDITAR a que já existe, mantendo o que foi
                    // digitado no formulário; nada é gravado até a pessoa
                    // revisar e clicar em Salvar (senha em branco = mantém a
                    // senha atual dela, como em toda edição).
                    PasswordEntry existing = sameKey.get(0);
                    editingEntry = existing;
                    passwordField.setPromptText(tr("prompt.password.edit"));
                    renderDetail(existing);
                    refreshVaultLayout();
                    setStatus(tr("save.dup.editing", existing.getService()), false);
                    return false;
                }
                if (choice == DuplicateChoice.REPLACE) {
                    replaced.addAll(sameKey);
                    // Substituir = editar a existente: a senha que ela tinha
                    // vai para o histórico em vez de sumir.
                    newEntry = draft.editedFrom(sameKey.get(0), now);
                    if (!UserPreferences.loadTotpEnabled()) {
                        newEntry = newEntry.withTotp(sameKey.get(0).getTotp());
                    }
                    previousEntry = sameKey.get(0);
                }
            }
        }
        List<PasswordEntry> updated = new ArrayList<>(entries);
        updated.removeIf(x -> replaced.stream().anyMatch(r -> r == x));
        updated.add(newEntry);
        if (!persist(updated)) {
            return false; // erro já mostrado; lista e formulário ficam como estavam
        }
        // Gravou: agora sim aplica na lista da tela.
        for (PasswordEntry old : replaced) {
            entries.remove(old);
            revealedEntries.remove(old);
        }
        entries.add(newEntry);

        // Lembrete de backup (ver checkBackupReminder): credencial nova ou
        // qualquer campo alterado = algo que o último backup não tem
        // (regra em BackupPolicy; salvar sem mudar nada não conta).
        if (BackupPolicy.savedCredentialNeedsBackup(previousEntry, newEntry)) {
            UserPreferences.markBackupPendingIfNeeded();
        }

        setStatus(tr("status.saved", service.trim()), true);
        editingEntry = null;
        formOpen = false;
        clearFormFields();
        if (credentialList != null) {
            pageSubtitle.setText(vaultCountText());
            credentialList.getSelectionModel().select(newEntry);
            renderDetail(newEntry);
            refreshVaultLayout();
        }

        // Aviso de senha duplicada: comparado DEPOIS de já ter salvo, porque
        // "sem bloquear nem nada" — a credencial já está garantida no cofre
        // antes de qualquer aviso aparecer na tela.
        PasswordEntry savedEntry = newEntry;
        List<String> outrosServicos = entries.stream()
                .filter(existing -> existing != savedEntry && existing.getPassword().equals(savedEntry.getPassword()))
                .map(PasswordEntry::getService)
                .distinct()
                .toList();
        if (!outrosServicos.isEmpty()) {
            showDuplicatePasswordWarning(savedEntry.getService(), String.join(", ", outrosServicos));
        }
        return true;
    }

    /**
     * Salvar no modo nota segura: só o título é obrigatório. Sem conta nem
     * senha, não há pergunta de duplicado (serviço + conta) nem aviso de
     * senha repetida.
     */
    private boolean saveNote() {
        String title = serviceField.getText() == null ? "" : serviceField.getText().strip();
        if (title.isEmpty()) {
            showError(tr("note.error.title"));
            return false;
        }
        String text = notesField.getText() == null ? "" : notesField.getText().strip();
        PasswordEntry draft = PasswordEntry.note(title, text)
                .withTags(PasswordEntry.parseTagInput(tagsField.getText()))
                .withFavorite(favoriteCheck.isSelected())
                .withFields(formFields());
        long now = System.currentTimeMillis();
        PasswordEntry previous = editingEntry;
        PasswordEntry saved = previous != null ? draft.editedFrom(previous, now) : draft.asNew(now);
        List<PasswordEntry> updated = new ArrayList<>(entries);
        updated.removeIf(x -> x == previous);
        updated.add(saved);
        if (!persist(updated)) {
            return false;
        }
        if (previous != null) {
            entries.remove(previous);
            revealedEntries.remove(previous);
        }
        entries.add(saved);
        if (BackupPolicy.savedCredentialNeedsBackup(previous, saved)) {
            UserPreferences.markBackupPendingIfNeeded();
        }
        setStatus(tr("note.saved", saved.getService()), true);
        editingEntry = null;
        formOpen = false;
        clearFormFields();
        if (credentialList != null) {
            pageSubtitle.setText(vaultCountText());
            credentialList.getSelectionModel().select(saved);
            renderDetail(saved);
            refreshVaultLayout();
        }
        return true;
    }

    /**
     * Botão "Editar selecionado": copia os dados da linha escolhida para o
     * formulário, deixando o campo de senha em branco (a senha real só
     * aparece se o usuário clicar em "Ver senha" antes, ou digitar uma nova).
     */
    private void onEdit() {
        PasswordEntry selected = selectedEntry();
        if (selected == null) {
            showError(tr("error.select.edit"));
            return;
        }
        if (serviceField == null) {
            initFormFields();
        }
        editingEntry = selected; // marca "modo edição" — ver onSave()
        serviceField.setText(selected.getService());
        accountField.setText(selected.getAccount());
        urlField.setText(selected.getUrl());
        notesField.setText(selected.getNotes());
        tagsField.setText(String.join(", ", selected.getTags()));
        favoriteCheck.setSelected(selected.isFavorite());
        setFormFields(selected.getFields());
        formIsNote = selected.isNote();
        formTotp = selected.getTotp();
        refreshFormTotp();
        passwordField.clear();
        passwordField.setPromptText(tr("prompt.password.edit"));
        setPasswordVisible(false);
        upperCheck.setSelected(selected.isUseUpper());
        lowerCheck.setSelected(selected.isUseLower());
        numberCheck.setSelected(selected.isUseNumbers());
        symbolCheck.setSelected(selected.isUseSymbols());
        lengthSpinner.getValueFactory().setValue(selected.getLength());
        setStatus(tr("status.editing", selected.getService()), false);
        formOpen = true;
        renderDetail(selected);
        refreshVaultLayout();
    }

    /**
     * "👁" no painel de detalhes: revela/oculta a senha da credencial
     * selecionada. Revelar exige confirmar a senha mestre (protege o caso de
     * o app ficar aberto sem supervisão). O painel de detalhes é redesenhado
     * para mostrar (ou voltar a mascarar) o valor.
     */
    private void onReveal() {
        PasswordEntry selected = selectedEntry();
        if (selected == null) {
            showError(tr("error.select.reveal"));
            return;
        }
        if (revealedEntries.contains(selected)) {
            revealedEntries.remove(selected);
            setStatus(tr("status.hidden"), true);
        } else {
            if (!askMasterPassword()) {
                return; // usuário cancelou ou errou a senha mestre
            }
            revealedEntries.add(selected);
            setStatus(tr("status.revealed", selected.getService()), true);
        }
        if (!formOpen) {
            renderDetail(selected);
        }
    }

    /**
     * Botão "Backup": salva uma cópia do cofre onde o usuário escolher.
     *
     * O arquivo gerado é uma cópia CRUA do vault.dat — ou seja, sai daqui já
     * criptografado, exatamente como está no disco. Em nenhum momento existe
     * uma versão em texto puro: não há exportação para CSV nem nada parecido,
     * justamente porque um backup legível anularia toda a criptografia.
     *
     * Para restaurar, basta copiar o arquivo por cima do vault.dat na pasta
     * do app; ele abre com a mesma senha mestre que tinha quando foi salvo.
     * O cabeçalho do arquivo carrega os parâmetros do algoritmo, então um
     * backup antigo continua abrindo mesmo depois de o app mudar de KDF.
     *
     * Pede a senha mestre antes, pelo mesmo motivo do "Ver senha": impedir que
     * alguém que encontre o app aberto e sem supervisão leve o cofre embora
     * num pendrive.
     */
    private void onBackup() {
        if (!askMasterPassword()) {
            return;
        }

        FileChooser chooser = new FileChooser();
        chooser.setTitle(tr("backup.chooser.title"));
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(tr("backup.chooser.filter"), "*.rvkv"));
        chooser.setInitialFileName("revolkov-vault-" + LocalDate.now() + ".rvkv");

        File destino = chooser.showSaveDialog(primaryStage);
        if (destino == null) {
            return; // usuário fechou a janela de "salvar como"
        }

        Path file = destino.toPath();
        try {
            // Grava o arquivo, confere lendo de volta e SÓ ENTÃO registra no
            // cofre (ver PasswordStorage.createBackup). Falha = nada muda.
            storage.createBackup(file, System.currentTimeMillis());
            // Zera o lembrete dos 30 dias (ver checkBackupReminder): a partir
            // de agora, o conteúdo do cofre existe fora desta máquina.
            UserPreferences.saveLastBackupAt(System.currentTimeMillis());
            refreshBackupPageIfShown();
            setStatus(tr("status.backup.success", destino.getName()), true);
            showBackupCreated(file, false);
        } catch (PasswordStorage.BackupNotRecordedException e) {
            // O arquivo existe e confere, mas o cofre não guardou o registro:
            // a página continua mostrando o estado de antes (não diz "em dia").
            AppLog.plain("backup criado, mas o registro no cofre falhou", e);
            showBackupCreated(file, true);
        } catch (IOException e) {
            // Pendrive removido no meio, pasta sem permissão de escrita, disco
            // cheio... nada disso pode derrubar o app, nem marcar como feito.
            AppLog.plain("falha ao criar o backup do cofre", e);
            showError(backupFailureText(e, file));
        }
    }

    /**
     * Mensagem de falha do backup em linguagem simples, por motivo (ver
     * BackupFailure). Só o caso "outro" mostra o detalhe técnico, porque aí
     * ele é a única pista. Em todos: nada foi marcado como feito.
     */
    private String backupFailureText(IOException e, Path file) {
        Path folder = file.toAbsolutePath().getParent();
        String where = folder == null ? file.toString() : folder.toString();
        String reason = switch (BackupFailure.classify(e, file)) {
            case DESTINATION_UNAVAILABLE -> tr("backup.failed.unavailable", where);
            case NO_PERMISSION -> tr("backup.failed.permission", where);
            case NO_SPACE -> tr("backup.failed.space", where);
            case VERIFY_FAILED -> tr("backup.failed.verify");
            case OTHER -> tr("error.backup.failed", String.valueOf(e.getMessage()));
        };
        return reason + "\n\n" + tr("backup.failed.nothing.changed");
    }

    private void refreshBackupPageIfShown() {
        if ("backup".equals(currentNav)) {
            showNav("backup");
        }
    }

    /**
     * Confirmação depois de criar o backup: nome do arquivo, pasta e a
     * conferência que foi feita de verdade (o arquivo foi lido de volta e é
     * idêntico ao gerado). "Abrir pasta" abre o Explorer na pasta do backup.
     */
    private void showBackupCreated(Path file, boolean notRecorded) {
        Alert alert = new Alert(notRecorded ? Alert.AlertType.WARNING : Alert.AlertType.INFORMATION);
        alert.setTitle(tr("backup.created.title"));
        alert.setHeaderText(tr(notRecorded ? "backup.created.unrecorded.header" : "backup.created.header"));
        Path folder = file.toAbsolutePath().getParent();
        String body = tr("backup.created.body", file.getFileName().toString(), folder == null ? "" : folder.toString())
                + "\n\n" + tr("backup.created.verified")
                + (notRecorded ? "\n\n" + tr("backup.created.unrecorded.body") : "");
        setWrappingContent(alert, body);
        ((Label) alert.getDialogPane().getContent()).setMaxWidth(440);
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        ButtonType openFolder = new ButtonType(tr("backup.created.open.folder"), ButtonBar.ButtonData.LEFT);
        ButtonType ok = new ButtonType(tr("button.close"), ButtonBar.ButtonData.OK_DONE);
        boolean canOpen = folder != null && java.awt.Desktop.isDesktopSupported()
                && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.OPEN);
        if (canOpen) {
            alert.getButtonTypes().setAll(openFolder, ok);
        } else {
            alert.getButtonTypes().setAll(ok);
        }
        if (alert.showAndWait().orElse(ok) == openFolder) {
            try {
                java.awt.Desktop.getDesktop().open(folder.toFile());
            } catch (IOException | RuntimeException ex) {
                AppLog.plain("falha ao abrir a pasta do backup", ex);
                setStatus(tr("backup.created.open.failed"), false);
            }
        }
    }

    /**
     * Botão "Restaurar": substitui todas as credenciais atuais pelas de um
     * arquivo de backup escolhido pelo usuário.
     *
     * Diferente do "Ver senha"/"Copiar senha" (que conferem a senha do cofre
     * JÁ ABERTO), aqui a senha digitada é conferida contra o PRÓPRIO ARQUIVO
     * escolhido — pode ser um backup antigo, ou até de uma senha mestre já
     * trocada, então a validação tem que ser contra o arquivo, não contra a
     * sessão atual.
     */
    private void onRestoreBackup() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(tr("restore.chooser.title"));
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(tr("backup.chooser.filter"), "*.rvkv"));

        File arquivo = chooser.showOpenDialog(primaryStage);
        if (arquivo == null) {
            return; // usuário fechou a janela de "abrir"
        }

        PasswordStorage restaurado = askRestorePassword(arquivo, true);
        if (restaurado != null) {
            storage = restaurado;
            entries.setAll(restaurado.loadAll());
            // As credenciais antigas (reveladas nesta sessão) não existem
            // mais como objetos na lista nova — IdentityHashMap nunca ia
            // "confundir" um objeto diferente com outro, mas não faz
            // sentido guardar referências a algo que já foi substituído.
            revealedEntries.clear();
            leakCounts.clear();
            leakCheckedAtThisSession = 0;
            leakLastAttemptFailed = false;
            leakLastFailedAt = 0;
            if ("vault".equals(currentNav) || "backup".equals(currentNav)) {
                showNav(currentNav); // o estado do backup é o do cofre restaurado
            }
            setStatus(tr("status.restore.success", arquivo.getName()), true);
        }
    }

    /**
     * Janela "digite a senha mestre do backup". Se a senha abrir o arquivo,
     * já EXECUTA a restauração ali dentro (grava o vault.dat e zera o
     * lembrete de backup) e devolve o cofre restaurado; null se não
     * restaurou. Quem chama decide o que fazer com a tela (trocar a lista
     * atual, ou seguir para a interface na primeira execução).
     *
     * confirmReplace=false na primeira execução: não há cofre atual para
     * substituir, então não faz sentido perguntar "substituir as N atuais?".
     *
     * Pede confirmação por dentro do próprio cabeçalho do diálogo (menciona
     * o nome do arquivo e o que vai acontecer), em vez de um segundo popup de
     * "tem certeza?" separado — menos cliques, mesma clareza.
     */
    private PasswordStorage askRestorePassword(File backupFile, boolean confirmReplace) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(tr("restore.title"));
        dialog.setHeaderText(tr("restore.header", backupFile.getName()));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);

        PasswordField field = new PasswordField();
        field.setPromptText(tr("prompt.master"));
        Label error = new Label();
        error.getStyleClass().add("error-label");
        VBox content = new VBox(10, field, error);
        dialog.getDialogPane().setContent(content);

        ButtonType okType = new ButtonType(tr("button.restore"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);

        Node okButton = dialog.getDialogPane().lookupButton(okType);
        field.setOnAction(e -> ((Button) okButton).fire()); // Enter confirma
        PasswordStorage[] restored = {null};
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            char[] typed = field.getText().toCharArray();
            try {
                // 1) Confere o backup INTEIRO (senha + conteúdo + cada
                //    credencial) sem gravar nada.
                PasswordStorage.BackupCheck checked = PasswordStorage.inspectBackup(backupFile.toPath(), typed);
                // 2) Só agora, sabendo quantas credenciais ele tem, pede a
                //    confirmação — o cofre atual ainda está intocado.
                if (confirmReplace && !confirmRestore(backupFile.getName(), checked.entryCount())) {
                    return; // desistiu: a janela fecha sem restaurar nada
                }
                // 3) Grava (temporário + move; volta ao anterior se falhar).
                restored[0] = PasswordStorage.restoreFromBackup(checked, typed);

                UserPreferences.saveLastBackupAt(System.currentTimeMillis());
            } catch (VaultCrypto.WrongPasswordException e) {
                // Esperado quando a senha não bate; só o TIPO vai para o log
                // (nunca a mensagem — vem do decrypt do backup).
                AppLog.fineVault("senha mestre não abriu o backup selecionado", e);
                error.setText(tr("error.master.wrong.backup"));
                event.consume();
            } catch (IOException e) {
                // Arquivo apagado/movido entre a escolha e o clique, pendrive
                // removido, permissão negada... o backup em si não é confiável
                // o bastante para presumir que vai continuar existindo.
                AppLog.plain("falha de IO ao restaurar backup", e);
                error.setText(tr("error.restore.failed", e.getMessage()));
                event.consume();
            } catch (PasswordStorage.VaultFileException e) {
                // Backup truncado/corrompido/de versão mais nova: o cofre
                // atual não foi tocado.
                AppLog.vault("backup selecionado não é um cofre legível", e);
                error.setText(e.reason() == PasswordStorage.VaultFileException.Reason.IO
                        ? tr("error.restore.failed", e.getMessage())
                        : tr("error.restore.corrupt"));
                event.consume();
            } finally {
                java.util.Arrays.fill(typed, '\0');
            }
        });

        Optional<ButtonType> result = dialog.showAndWait();
        return result.isPresent() && result.get() == okType ? restored[0] : null;
    }

    /**
     * "Verificar um backup": escolhe um .rvkv, pede a senha mestre DAQUELE
     * backup e o lê por inteiro (senha, conteúdo e cada credencial) com o
     * mesmo inspectBackup da restauração — mas sem gravar nada. Responde se
     * ele abriria, quantas credenciais tem e de quando é o arquivo.
     */
    private void onVerifyBackup() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(tr("verify.chooser.title"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(tr("backup.chooser.filter"), "*.rvkv"));
        File file = chooser.showOpenDialog(primaryStage);
        if (file == null) {
            return;
        }
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(tr("verify.title"));
        dialog.setHeaderText(tr("verify.header", file.getName()));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);
        Label help = new Label(tr("verify.help"));
        help.setWrapText(true);
        help.setMaxWidth(380);
        help.getStyleClass().add("field-help");
        PasswordField field = new PasswordField();
        field.setPromptText(tr("prompt.master"));
        Label error = new Label();
        error.setWrapText(true);
        error.setMaxWidth(380);
        error.getStyleClass().add("error-label");
        dialog.getDialogPane().setContent(new VBox(10, help, field, error));
        ButtonType okType = new ButtonType(tr("verify.button"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);
        Node okButton = dialog.getDialogPane().lookupButton(okType);
        field.setOnAction(e -> ((Button) okButton).fire());
        int[] count = {-1};
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            char[] typed = field.getText().toCharArray();
            try {
                count[0] = PasswordStorage.inspectBackup(file.toPath(), typed).entryCount();
            } catch (VaultCrypto.WrongPasswordException e) {
                AppLog.fineVault("senha não abriu o backup a verificar", e);
                error.setText(tr("verify.wrong.password"));
                event.consume();
            } catch (PasswordStorage.VaultFileException e) {
                AppLog.vault("backup a verificar não é um cofre legível", e);
                error.setText(vaultFileErrorText(e));
                event.consume();
            } catch (IOException e) {
                AppLog.plain("falha de IO ao verificar backup", e);
                error.setText(tr("verify.unreadable", String.valueOf(e.getMessage())));
                event.consume();
            } finally {
                java.util.Arrays.fill(typed, '\0');
            }
        });
        if (dialog.showAndWait().orElse(cancelType) != okType || count[0] < 0) {
            return;
        }
        String modified;
        String size;
        try {
            modified = formatDateTime(Files.getLastModifiedTime(file.toPath()).toMillis());
            size = String.format(language, "%.1f KB", Files.size(file.toPath()) / 1024.0);
        } catch (IOException e) {
            modified = "—";
            size = "—";
        }
        showInfo(tr("verify.ok.header"), tr(count[0] == 1 ? "verify.ok.body.one" : "verify.ok.body.other",
                file.getName(), count[0], modified, size));
    }

    /** "Este backup tem N credenciais; substituir o cofre atual (M)?" */
    private boolean confirmRestore(String fileName, int backupCount) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.setTitle(tr("restore.title"));
        alert.setHeaderText(tr(backupCount == 1 ? "restore.confirm.header.one" : "restore.confirm.header.other",
                fileName, backupCount));
        setWrappingContent(alert, tr("restore.confirm.content", entries.size()));
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        ButtonType okType = new ButtonType(tr("button.restore"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(okType, cancelType);
        return alert.showAndWait().orElse(cancelType) == okType;
    }

    // ------------------------------------------------------------------
    // Importar de outro gerenciador (CSV) — ver CsvParser e VaultImporter.
    // ------------------------------------------------------------------

    /**
     * "Cofre -> Importar de outro gerenciador...": escolhe um CSV exportado,
     * detecta o formato pelo cabeçalho, deixa o usuário conferir/ajustar o
     * mapeamento de colunas numa prévia, e adiciona as credenciais ao cofre.
     * No fim, oferece apagar o arquivo exportado (que está em texto puro).
     */
    private void onImport() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(tr("import.chooser.title"));
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(tr("import.chooser.filter"), "*.csv"));
        File file = chooser.showOpenDialog(primaryStage);
        if (file == null) {
            return;
        }

        List<List<String>> rows;
        try {
            rows = CsvParser.parse(decodeCsv(Files.readAllBytes(file.toPath())));
        } catch (IOException | RuntimeException e) {
            AppLog.plain("falha ao ler o CSV para importar", e);
            showError(tr("import.error.read", String.valueOf(e.getMessage())));
            return;
        }
        if (rows.size() < 2) {
            showError(tr("import.error.empty"));
            return;
        }
        List<String> headers = rows.get(0);
        List<List<String>> dataRows = new ArrayList<>(rows.subList(1, rows.size()));

        // --- seletor de formato de origem ---
        ComboBox<VaultImporter.Preset> presetCombo = new ComboBox<>();
        presetCombo.getItems().add(null); // "Genérico / outro"
        presetCombo.getItems().addAll(VaultImporter.presets());
        presetCombo.setConverter(new StringConverter<>() {
            @Override public String toString(VaultImporter.Preset p) {
                return p == null ? tr("import.source.generic") : p.displayName();
            }
            @Override public VaultImporter.Preset fromString(String s) { return null; }
        });

        // --- combos de mapeamento coluna -> campo ---
        List<String> columnOptions = new ArrayList<>();
        columnOptions.add(null); // "(nenhuma)"
        columnOptions.addAll(headers);
        StringConverter<String> headerConv = new StringConverter<>() {
            @Override public String toString(String s) { return s == null ? tr("import.map.none") : s; }
            @Override public String fromString(String s) { return s; }
        };
        List<Field> mappable = List.of(Field.SERVICE, Field.ACCOUNT, Field.PASSWORD, Field.URL, Field.NOTES);
        Map<Field, ComboBox<String>> combos = new EnumMap<>(Field.class);
        for (Field f : mappable) {
            ComboBox<String> c = new ComboBox<>();
            c.getItems().addAll(columnOptions);
            c.setConverter(headerConv);
            c.setMaxWidth(Double.MAX_VALUE);
            combos.put(f, c);
        }

        // --- prévia ---
        TableView<PasswordEntry> preview = new TableView<>();
        preview.setPrefHeight(170);
        preview.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        preview.getColumns().addAll(List.of(
                previewCol(tr("service"), "service"),
                previewCol(tr("account"), "account"),
                previewCol(tr("url"), "url")));
        TableColumn<PasswordEntry, String> pwCol = new TableColumn<>(tr("password"));
        pwCol.setCellValueFactory(d -> new ReadOnlyStringWrapper(MASKED_PASSWORD));
        preview.getColumns().add(pwCol);
        Label countLabel = new Label();
        countLabel.getStyleClass().add("status-neutral");

        // --- o que fazer com duplicados (serviço + conta iguais) ---
        ToggleGroup dedupe = new ToggleGroup();
        RadioButton rbSkip = dedupeRadio(dedupe, tr("import.dedupe.skip"), "skip", true);
        RadioButton rbReplace = dedupeRadio(dedupe, tr("import.dedupe.replace"), "replace", false);
        RadioButton rbKeep = dedupeRadio(dedupe, tr("import.dedupe.keep"), "keep", false);

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(tr("import.title"));
        dialog.setHeaderText(tr("import.header"));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);
        ButtonType importType = new ButtonType(tr("import.button"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(importType, cancelType);
        Node importButton = dialog.getDialogPane().lookupButton(importType);

        Runnable refresh = () -> {
            Map<Field, Integer> m = currentMapping(combos, presetCombo.getValue(), headers);
            List<String> accFallback = presetCombo.getValue() == null
                    ? null : presetCombo.getValue().aliases().get(Field.ACCOUNT);
            int previewN = Math.min(8, dataRows.size());
            preview.getItems().setAll(
                    VaultImporter.build(dataRows.subList(0, previewN), m, accFallback, headers).entries());
            VaultImporter.Result full = VaultImporter.build(dataRows, m, accFallback, headers);
            countLabel.setText(tr("import.preview", full.entries().size(), full.totalRows()));
            importButton.setDisable(m.get(Field.PASSWORD) < 0);
        };

        presetCombo.valueProperty().addListener((o, oldV, p) -> {
            Map<Field, Integer> am = VaultImporter.autoMap(headers, p);
            combos.forEach((f, c) -> c.setValue(am.get(f) >= 0 ? headers.get(am.get(f)) : null));
            refresh.run();
        });
        combos.values().forEach(c -> c.valueProperty().addListener((o, a, b) -> refresh.run()));

        presetCombo.setValue(VaultImporter.detect(headers)); // dispara o listener -> preenche combos + refresh

        GridPane mapGrid = new GridPane();
        mapGrid.setHgap(10);
        mapGrid.setVgap(6);
        ColumnConstraints lc = new ColumnConstraints();
        lc.setMinWidth(70);
        ColumnConstraints fc = new ColumnConstraints();
        fc.setHgrow(Priority.ALWAYS);
        mapGrid.getColumnConstraints().addAll(lc, fc);
        int gr = 0;
        for (Field f : mappable) {
            mapGrid.addRow(gr++, new Label(tr(fieldLabelKey(f)) + ":"), combos.get(f));
        }

        VBox content = new VBox(12,
                new HBox(8, new Label(tr("import.source")), presetCombo),
                mapGrid,
                countLabel,
                preview,
                new Label(tr("import.dedupe")),
                new VBox(4, rbSkip, rbReplace, rbKeep));
        content.setPrefWidth(520);
        dialog.getDialogPane().setContent(content);

        if (dialog.showAndWait().orElse(cancelType) != importType) {
            return;
        }

        Map<Field, Integer> mapping = currentMapping(combos, presetCombo.getValue(), headers);
        List<String> accFallback = presetCombo.getValue() == null
                ? null : presetCombo.getValue().aliases().get(Field.ACCOUNT);
        VaultImporter.Result built = VaultImporter.build(dataRows, mapping, accFallback, headers,
                UserPreferences.loadTotpEnabled());

        String mode = (String) dedupe.getSelectedToggle().getUserData();
        // Trabalha numa cópia: `entries` só muda se o cofre for gravado.
        List<PasswordEntry> updated = new ArrayList<>(entries);
        Set<String> keys = new HashSet<>();
        for (PasswordEntry e : updated) {
            keys.add(dedupeKey(e));
        }
        int added = 0;
        int skippedDup = 0;
        long importedAt = System.currentTimeMillis();
        for (PasswordEntry imported : built.entries()) {
            PasswordEntry e = imported.asNew(importedAt); // identificador e datas próprios
            String k = dedupeKey(e);
            boolean dup = keys.contains(k);
            if (dup && "skip".equals(mode)) {
                skippedDup++;
                continue;
            }
            if (dup && "replace".equals(mode)) {
                updated.removeIf(x -> dedupeKey(x).equals(k));
            }
            updated.add(e);
            keys.add(k);
            added++;
        }
        if (added > 0) {
            if (!persist(updated)) {
                return; // nada importado: lista e cofre continuam como antes
            }
            entries.setAll(updated);
            revealedEntries.removeIf(x -> updated.stream().noneMatch(u -> u == x));
        }
        if (BackupPolicy.importNeedsBackup(added)) {
            UserPreferences.markBackupPendingIfNeeded(); // ver checkBackupReminder
        }
        AppLog.plain("importadas " + added + " credenciais de arquivo CSV");
        refreshBackupPageIfShown(); // a importação muda o estado "há alterações"
        setStatus(tr("import.result", added, skippedDup, built.skippedNoPassword()), true);
        offerToShred(file.toPath());
    }

    /** Recolhe o mapeamento atual dos combos + TOTP/pasta do preset selecionado. */
    private Map<Field, Integer> currentMapping(Map<Field, ComboBox<String>> combos,
                                               VaultImporter.Preset preset, List<String> headers) {
        Map<Field, Integer> m = new EnumMap<>(Field.class);
        for (Field f : Field.values()) {
            m.put(f, -1);
        }
        combos.forEach((f, c) -> m.put(f, c.getValue() == null ? -1 : headers.indexOf(c.getValue())));
        if (preset != null) {
            Map<Field, Integer> pm = VaultImporter.autoMap(headers, preset);
            m.put(Field.TOTP, pm.get(Field.TOTP));   // não é mapeável pelo usuário
            m.put(Field.FOLDER, pm.get(Field.FOLDER));
            m.put(Field.FIELDS, pm.get(Field.FIELDS));
            m.put(Field.TYPE, pm.get(Field.TYPE));
        }
        return m;
    }

    private TableColumn<PasswordEntry, String> previewCol(String title, String property) {
        TableColumn<PasswordEntry, String> col = new TableColumn<>(title);
        col.setCellValueFactory(new PropertyValueFactory<>(property));
        return col;
    }

    private RadioButton dedupeRadio(ToggleGroup group, String label, String data, boolean selected) {
        RadioButton r = new RadioButton(label);
        r.setToggleGroup(group);
        r.setUserData(data);
        r.setSelected(selected);
        return r;
    }

    private static String fieldLabelKey(Field f) {
        return switch (f) {
            case ACCOUNT -> "account";
            case PASSWORD -> "password";
            case URL -> "url";
            case NOTES -> "notes";
            default -> "service";
        };
    }

    private static String dedupeKey(PasswordEntry e) {
        return (e.getService() + "\u0000" + e.getAccount()).toLowerCase(Locale.ROOT).strip();
    }

    /** Detecta BOM (UTF-8 / UTF-16 LE / BE) e decodifica; senão, assume UTF-8. */
    private static String decodeCsv(byte[] bytes) {
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * Depois de importar, oferece apagar o arquivo exportado — ele está em
     * texto puro, com todas as senhas. "Apagar" aqui sobrescreve o conteúdo
     * com bytes aleatórios antes de remover: dificulta a recuperação, mas não
     * é garantia absoluta em SSD (o texto do diálogo diz isso).
     */
    private void offerToShred(Path file) {
        Alert alert = new Alert(Alert.AlertType.WARNING);
        alert.setTitle(tr("import.shred.title"));
        alert.setHeaderText(tr("import.shred.header", file.getFileName().toString()));
        setWrappingContent(alert, tr("import.shred.content"));
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        ButtonType deleteType = new ButtonType(tr("import.shred.button"), ButtonBar.ButtonData.OK_DONE);
        ButtonType keepType = new ButtonType(tr("import.shred.keep"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(keepType, deleteType);
        if (alert.showAndWait().orElse(keepType) != deleteType) {
            return;
        }
        try {
            SecureDelete.overwriteAndDelete(file);
            setStatus(tr("import.shred.done"), true);
        } catch (IOException e) {
            AppLog.plain("falha ao apagar o arquivo importado com sobrescrita", e);
            setStatus(tr("import.shred.failed"), false);
        }
    }

    /**
     * Botão "Excluir selecionado": pede confirmação antes (ação destrutiva e
     * irreversível) e só então remove a credencial da lista e do arquivo.
     */
    private void onDelete() {
        PasswordEntry selected = selectedEntry();
        if (selected == null) {
            showError(tr("error.select.delete"));
            return;
        }
        if (!confirmDelete(selected)) {
            return;
        }
        // "Excluir" move para a lixeira (30 dias); excluir de vez é na página Lixeira.
        List<PasswordEntry> updated = new ArrayList<>(entries);
        updated.removeIf(x -> x == selected);
        List<PasswordEntry> trash = new ArrayList<>(storage.loadTrash());
        trash.add(0, selected.trashed(System.currentTimeMillis()));
        if (!persist(updated, trash)) {
            return; // não gravou: a credencial continua na lista e no cofre
        }
        if (BackupPolicy.deletionNeedsBackup()) {
            UserPreferences.markBackupPendingIfNeeded(); // ver checkBackupReminder
        }
        entries.remove(selected);
        revealedEntries.remove(selected);
        setStatus(tr("status.trashed"), true);
        formOpen = false;
        editingEntry = null;
        if (credentialList != null) {
            pageSubtitle.setText(vaultCountText());
            renderDetail(selectedEntry());
            refreshVaultLayout();
        }
    }

    /** Mostra um alerta de confirmação e devolve true só se o usuário clicar em "Excluir". */
    private boolean confirmDelete(PasswordEntry entry) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.setTitle(tr("delete.title"));
        alert.setHeaderText(tr("delete.header", entry.getService()));
        setWrappingContent(alert, tr("delete.content"));
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);

        // Trocamos os botões padrão (que viriam em inglês) por versões em
        // português, cada uma com seu próprio ButtonType.
        ButtonType deleteType = new ButtonType(tr("button.delete"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(deleteType, cancelType);

        Optional<ButtonType> result = alert.showAndWait(); // pausa aqui até o usuário responder
        return result.isPresent() && result.get() == deleteType;
    }

    /**
     * Botão "Copiar senha" do painel de detalhes: copia a senha da credencial
     * que o painel está mostrando, depois de confirmar a senha mestre.
     *
     * Antes este método lia o campo de senha do FORMULÁRIO (herança da tela
     * antiga, em que o botão ficava ao lado do formulário). No painel de 3
     * colunas isso quebrava de dois jeitos: o formulário só é criado depois
     * de abrir "Nova credencial"/"Editar" (initFormFields é preguiçoso), então
     * clicar em "Copiar senha" logo depois de desbloquear dava
     * NullPointerException — o JavaFX engole a exceção do clique e o botão
     * parecia simplesmente morto; e, se o formulário já tivesse sido aberto e
     * cancelado, sobrava texto velho no campo e era ELE que ia pra área de
     * transferência, sem nem pedir a senha mestre.
     */
    private void onCopy(PasswordEntry target) {
        if (target == null) {
            showError(tr("error.select.copy"));
            return;
        }
        if (!askMasterPassword()) {
            return;
        }
        copyToClipboard(target.getPassword());
    }

    /**
     * Botão "Copiar login": joga o e-mail/usuário da credencial selecionada na
     * área de transferência. Diferente de "Copiar senha", NÃO pede a senha
     * mestre (o login não é segredo) e NÃO agenda limpeza automática.
     */
    private void onCopyLogin() {
        PasswordEntry selected = selectedEntry();
        if (selected == null) {
            // O botão já fica desabilitado sem seleção (ver nothingSelected em
            // buildTable); esta checagem é só a mesma rede de segurança dos
            // outros "on...".
            showError(tr("error.select.copy.login"));
            return;
        }
        copyToClipboard(selected.getAccount(), tr("status.login.copied"), false);
    }

    /**
     * Escreve um texto na área de transferência do Windows.
     *
     * Parece exagero pra uma coisa tão simples, mas tem um motivo: quando a
     * cópia vinha logo depois do diálogo da senha mestre, o texto não chegava
     * no Ctrl+V. Escrever na área de transferência no mesmo instante em que a
     * janela modal está sendo fechada não funciona — quem "dona" o conteúdo
     * copiado é uma janela do app, e nesse momento o Windows ainda está
     * destruindo a janela do diálogo e devolvendo o foco para a principal.
     *
     * Por isso a escrita é adiada com Platform.runLater (roda no próximo
     * "pulso" do JavaFX, com o diálogo já fechado de verdade) e o resultado é
     * conferido lendo a área de transferência de volta. Se mesmo assim não
     * tiver colado, tentamos mais uma vez antes de avisar o usuário — melhor
     * dizer que falhou do que mostrar "✓ Senha copiada!" e o Ctrl+V trazer
     * outra coisa.
     */
    private void copyToClipboard(String value) {
        // Cópia de SENHA: mensagem com o prazo e limpeza automática (ver
        // scheduleClipboardClear); fica fora do histórico do Windows.
        copyToClipboard(value, tr("status.copied", clipboardDelayText(UserPreferences.loadClipboardClearSeconds())), true);
    }

    /** "30 s" / "1 min" / "2 min" / "5 min" no idioma atual. */
    private String clipboardDelayText(int seconds) {
        return seconds < 60 ? tr("clipboard.seconds", seconds) : tr("clipboard.minutes", seconds / 60);
    }

    /**
     * Versão parametrizada de copyToClipboard: a mesma escrita adiada + segunda
     * tentativa, mas deixando quem chama escolher a mensagem de sucesso e se a
     * área de transferência deve ser limpa depois.
     *
     * O login (e-mail/usuário) usa autoClear=false: é um identificador, não um
     * segredo, então apagá-lo do Ctrl+V depois de alguns minutos só
     * surpreenderia o usuário. Só a senha passa pelo scheduleClipboardClear
     * (e só ela é marcada como fora do histórico — ver writeToClipboard).
     */
    private void copyToClipboard(String value, String successMessage, boolean autoClear) {
        Platform.runLater(() -> {
            if (writeToClipboard(value, autoClear)) {
                setStatus(successMessage, true);
                if (autoClear) {
                    scheduleClipboardClear(value);
                }
                return;
            }
            // Segunda tentativa, mais um pulso depois: normalmente outra janela
            // (um gerenciador de área de transferência, por exemplo) estava
            // segurando o clipboard no primeiro tento.
            Platform.runLater(() -> {
                if (writeToClipboard(value, autoClear)) {
                    setStatus(successMessage, true);
                    if (autoClear) {
                        scheduleClipboardClear(value);
                    }
                } else {
                    showNotice(tr("status.copy.failed")); // faixa: some só quando a pessoa dispensa
                }
            });
        });
    }

    /**
     * Agenda a limpeza da área de transferência no prazo escolhido em
     * Configurações (30 s a 5 min; padrão 1 min) depois de uma cópia
     * bem-sucedida — proteção contra alguém colar a senha muito tempo
     * depois, num programa qualquer, sem querer (ou sem lembrar que ela ainda
     * estava lá).
     *
     * Cancela qualquer temporizador anterior antes de criar um novo: copiar
     * uma segunda senha reinicia a contagem para ELA, em vez de acumular
     * vários temporizadores tentando limpar valores diferentes.
     *
     * Ao final do prazo, só limpa se a área de transferência AINDA tiver
     * exatamente esse valor (ClipboardGuard) — se o usuário já copiou outra
     * coisa nesse meio tempo (mesmo algo de fora do app), essa cópia alheia
     * não é apagada. O temporizador morre com o processo, por isso a mesma
     * limpeza roda também ao bloquear (lockVault) e ao sair (stop).
     *
     * IMPORTANTE (limite desta proteção): isso só cobre cópias feitas pelo
     * botão "Copiar senha" deste app. Selecionar o texto no campo de senha e
     * usar Ctrl+C manualmente não passa por aqui, e portanto não é limpo
     * automaticamente.
     */
    private void scheduleClipboardClear(String value) {
        if (clipboardClearTimer != null) {
            clipboardClearTimer.stop();
        }
        clipboardGuard.remember(value);
        clipboardClearTimer = new PauseTransition(Duration.seconds(UserPreferences.loadClipboardClearSeconds()));
        clipboardClearTimer.setOnFinished(e -> clearClipboardIfOurs());
        clipboardClearTimer.play();
    }

    /** Apaga a área de transferência só se ela ainda tem a senha que o app copiou. */
    private void clearClipboardIfOurs() {
        if (clipboardClearTimer != null) {
            clipboardClearTimer.stop();
        }
        if (!clipboardGuard.isHoldingCopy()) {
            return;
        }
        try {
            Clipboard clipboard = Clipboard.getSystemClipboard();
            if (clipboardGuard.shouldClear(clipboard.getString())) {
                clipboard.clear();
            }
        } catch (RuntimeException e) {
            // Área de transferência travada por outro programa: não há o que
            // fazer, e isso não pode impedir o bloqueio nem o encerramento.
            AppLog.plain("falha ao limpar a área de transferência", e);
        }
        clipboardGuard.forget();
    }

    /**
     * Formatos especiais do Windows que pedem para o histórico (Win+V), a
     * sincronização na nuvem e monitores de área de transferência ignorarem
     * esta cópia. O JavaFX grava um formato desconhecido com o próprio nome
     * (RegisterClipboardFormat) e um ByteBuffer como bytes crus — 4 bytes
     * zero = DWORD 0 = "não incluir". Sem código nativo. Programas que não
     * respeitam esses formatos podem guardar a cópia mesmo assim (o texto de
     * ajuda em Configurações avisa).
     */
    private static final List<String> WINDOWS_NO_HISTORY_FORMATS = List.of(
            "ExcludeClipboardContentFromMonitorProcessing",
            "CanIncludeInClipboardHistory",
            "CanUploadToCloudClipboard");

    private static javafx.scene.input.DataFormat dataFormat(String id) {
        javafx.scene.input.DataFormat existing = javafx.scene.input.DataFormat.lookupMimeType(id);
        return existing != null ? existing : new javafx.scene.input.DataFormat(id);
    }

    /** Faz a escrita em si e devolve true só se a área de transferência realmente ficou com o texto. */
    private boolean writeToClipboard(String value, boolean keepOutOfHistory) {
        Clipboard clipboard = Clipboard.getSystemClipboard();
        ClipboardContent content = new ClipboardContent();
        content.putString(value);
        if (keepOutOfHistory && System.getProperty("os.name", "").startsWith("Windows")) {
            for (String id : WINDOWS_NO_HISTORY_FORMATS) {
                content.put(dataFormat(id), java.nio.ByteBuffer.wrap(new byte[4]));
            }
        }
        try {
            clipboard.setContent(content);
        } catch (RuntimeException e) {
            // setContent pode falhar se outro programa estiver com a área de
            // transferência travada; nesse caso é só reportar que não deu.
            AppLog.plain("falha ao escrever na área de transferência", e);
            return false;
        }
        return value.equals(clipboard.getString());
    }

    /**
     * Chamado quando o usuário sai do campo "Serviço". Se já existe uma
     * credencial salva pra esse mesmo serviço, copia as opções de geração
     * usadas da última vez (maiúsculas, símbolos, tamanho...), pra manter
     * consistência sem o usuário precisar lembrar/reconfigurar tudo de novo.
     */
    private void loadPreferencesForService(String service) {
        if (service == null || service.isBlank()) {
            return;
        }
        // Stream + filter + findFirst: percorre a lista procurando a primeira
        // credencial cujo serviço bate (ignorando maiúsculas/minúsculas).
        Optional<PasswordEntry> existing = entries.stream()
                .filter(entry -> entry.getService().equalsIgnoreCase(service.trim()))
                .findFirst();
        // ifPresent só executa o bloco se realmente encontrou alguma coisa.
        existing.ifPresent(entry -> {
            upperCheck.setSelected(entry.isUseUpper());
            lowerCheck.setSelected(entry.isUseLower());
            numberCheck.setSelected(entry.isUseNumbers());
            symbolCheck.setSelected(entry.isUseSymbols());
            lengthSpinner.getValueFactory().setValue(entry.getLength());
            setStatus(tr("status.prefs.loaded", entry.getService()), false);
        });
    }

    /** Zera os controles do formulário de credencial. Não mexe na seleção da lista. */
    private void clearFormFields() {
        if (serviceField == null) {
            return;
        }
        serviceField.clear();
        accountField.clear();
        urlField.clear();
        notesField.clear();
        tagsField.clear();
        favoriteCheck.setSelected(false);
        setFormFields(List.of());
        formIsNote = false;
        formTotp = "";
        refreshFormTotp();
        passwordField.clear();
        passwordField.setPromptText(tr("prompt.password"));
        setPasswordVisible(false);
        upperCheck.setSelected(true);
        lowerCheck.setSelected(true);
        numberCheck.setSelected(true);
        symbolCheck.setSelected(true);
        lengthSpinner.getValueFactory().setValue(14);
    }

    /**
     * Atualiza a mensagem de status embaixo dos botões, trocando a classe CSS
     * pra deixar o texto verde (sucesso) ou cinza (mensagem neutra/informativa).
     */
    private void setStatus(String message, boolean success) {
        statusLabel.getStyleClass().removeAll("status-success", "status-neutral");
        statusLabel.getStyleClass().add(success ? "status-success" : "status-neutral");
        statusLabel.setText(message);
        if (statusClearTimer != null) {
            statusClearTimer.stop();
        }
        if (message != null && !message.isBlank()) {
            statusClearTimer = new PauseTransition(Duration.seconds(8));
            statusClearTimer.setOnFinished(e -> statusLabel.setText(""));
            statusClearTimer.playFromStart();
        }
    }

    /** Apaga a mensagem do rodapé na hora (ex.: ao trocar de página). */
    private void clearStatus() {
        if (statusClearTimer != null) {
            statusClearTimer.stop();
        }
        if (statusLabel != null) {
            statusLabel.setText("");
        }
    }

    /**
     * Grava a lista no cofre. Se a gravação falhar, mostra o erro traduzido e
     * devolve false — o PasswordStorage garante que nem o arquivo nem o que
     * ele tem em memória mudaram, então basta o chamador não aplicar a
     * mudança em `entries`.
     */
    private boolean persist(List<PasswordEntry> updated) {
        try {
            storage.saveAll(updated);
            return true;
        } catch (IOException | RuntimeException e) {
            AppLog.plain("falha ao gravar o cofre; nenhuma alteração aplicada", e);
            showError(tr("error.save.failed", String.valueOf(e.getMessage())));
            return false;
        }
    }

    /** Igual a persist(updated), mas gravando também a lixeira. */
    private boolean persist(List<PasswordEntry> updated, List<PasswordEntry> trash) {
        try {
            storage.saveAll(updated, trash);
            return true;
        } catch (IOException | RuntimeException e) {
            AppLog.plain("falha ao gravar o cofre; nenhuma alteração aplicada", e);
            showError(tr("error.save.failed", String.valueOf(e.getMessage())));
            return false;
        }
    }

    private enum DuplicateChoice { EDIT_EXISTING, REPLACE, KEEP_BOTH, CANCEL }

    /** Já existe serviço+conta igual: substituir, manter as duas ou cancelar? */
    private DuplicateChoice askDuplicateOnSave(String service, String account) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.setTitle(tr("save.dup.title"));
        alert.setHeaderText(tr("save.dup.header", service, account));
        setWrappingContent(alert, tr("save.dup.content"));
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        ButtonType editType = new ButtonType(tr("save.dup.edit"), ButtonBar.ButtonData.OK_DONE);
        ButtonType replaceType = new ButtonType(tr("save.dup.replace"), ButtonBar.ButtonData.OTHER);
        ButtonType keepType = new ButtonType(tr("save.dup.keep"), ButtonBar.ButtonData.OTHER);
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(editType, replaceType, keepType, cancelType);
        ButtonType answer = alert.showAndWait().orElse(cancelType);
        if (answer == editType) {
            return DuplicateChoice.EDIT_EXISTING;
        }
        if (answer == replaceType) {
            return DuplicateChoice.REPLACE;
        }
        return answer == keepType ? DuplicateChoice.KEEP_BOTH : DuplicateChoice.CANCEL;
    }

    /**
     * Pega a trava de instância única da pasta do cofre. Mantida num campo
     * estático até o processo terminar (o sistema operacional solta sozinho).
     * Devolve false se outra instância já está aberta — depois de avisar.
     */
    private boolean acquireInstanceLock() {
        try {
            instanceLock = VaultLock.tryAcquire(PasswordStorage.defaultDirectory());
        } catch (IOException e) {
            // Não deu nem para criar o arquivo de trava (pasta sem permissão?).
            // Segue sem trava: impedir o acesso ao cofre seria pior, e um
            // problema real de gravação aparece depois, no salvar, com aviso.
            AppLog.plain("não foi possível criar a trava de instância única", e);
            return true;
        }
        if (instanceLock != null) {
            return true;
        }
        Alert alert = new Alert(Alert.AlertType.WARNING);
        alert.setTitle(APP_NAME);
        alert.setHeaderText(tr("instance.running.header"));
        setWrappingContent(alert, tr("instance.running.content"));
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        alert.showAndWait();
        return false;
    }

    /**
     * Prepara o cofre antes da tela principal aparecer. Existem três caminhos:
     *
     * 1. PRIMEIRA EXECUÇÃO (não há senha mestre cadastrada):
     *    pede para criar uma senha mestre e cria um cofre criptografado vazio.
     *
     * 2. ATUALIZAÇÃO DA VERSÃO ANTIGA (existe senha mestre, mas ainda não
     *    existe cofre criptografado): pede a senha e converte o antigo
     *    passwords.txt em texto puro para o novo formato criptografado.
     *
     * 3. USO NORMAL (cofre criptografado já existe): pede a senha mestre e
     *    desbloqueia o cofre.
     *
     * Devolve false se o usuário fechar/cancelar a janela — nesse caso o app
     * simplesmente não abre.
     */
    private boolean setUpVault() {
        // Reset de cofre agendado (ver VaultReset): alguém que perdeu a senha
        // mestre pediu, com 72h de carência, para começar do zero. Isto roda
        // ANTES do desbloqueio: se a carência venceu, o cofre é movido para a
        // quarentena aqui e o fluxo cai no "criar senha mestre nova"; se ainda
        // está na carência, oferecemos cancelar (para quem lembrou a senha).
        VaultReset.Pending pendingReset = VaultReset.check();
        if (pendingReset.present()) {
            if (pendingReset.due()) {
                executeScheduledReset();
            } else if (!keepScheduledReset(pendingReset.scheduledAt())) {
                VaultReset.cancel();
            }
        }

        // Caminho 1 (normal): o cofre criptografado existe. Quem valida a senha
        // é o PRÓPRIO cofre — se a chave derivada estiver errada, a tag do
        // AES-GCM não confere e o unlock falha. Era isso que o master.key fazia
        // antes, de forma redundante e com um algoritmo mais fraco.
        if (PasswordStorage.vaultExists()) {
            if (!unlockExistingVault()) {
                return false;
            }
            warnIfOpenedFromBackup();
            // O master.key não é mais usado para nada. Enquanto existisse, ele
            // seria o elo fraco: um atacante atacaria o hash dele (PBKDF2) em
            // vez do cofre (Argon2id), e descobrir a senha por ali abriria o
            // cofre do mesmo jeito.
            masterPasswordService.deleteKeyFile();
            // Cofre que já existia antes da frase de recuperação existir: se
            // nunca foi oferecida, oferece agora (ver o método).
            offerRecoveryPhraseRetrofitIfNeeded();
            return true;
        }

        // Caminho 2: versão antiga do app, em que existia master.key e as
        // credenciais ficavam em passwords.txt, em texto puro. Aqui o master.key
        // ainda é a única forma de conferir a senha antes de criar o cofre.
        if (masterPasswordService.isRegistered()) {
            String password = askLegacyMasterPassword();
            if (password == null) {
                return false;
            }
            // createNew() importa o passwords.txt e apaga o arquivo antigo.
            if (!createVault(password)) {
                return false;
            }
            masterPasswordService.deleteKeyFile();
            return offerRecoveryPhraseOnCreation();
        }

        // Caminho 3: primeira execução nesta máquina. Além de criar uma
        // senha mestre, dá para começar de um backup (.rvkv) — computador
        // novo, Windows reinstalado. Desistir da restauração volta para cá.
        while (true) {
            boolean[] wantsRestore = {false};
            String newPassword = askNewMasterPassword(wantsRestore);
            if (wantsRestore[0]) {
                if (restoreOnFirstRun()) {
                    return true;
                }
                continue;
            }
            if (newPassword == null) {
                return false;
            }
            if (!createVault(newPassword)) {
                return false;
            }
            return offerRecoveryPhraseOnCreation();
        }
    }

    /**
     * "Restaurar de um backup" na primeira execução: escolhe o .rvkv, confere
     * com a senha mestre DO BACKUP e grava como o cofre desta máquina
     * (PasswordStorage.restoreFromBackup — com a pasta vazia não há nada a
     * preservar; se falhar, nenhum vault.dat fica para trás). Devolve true se
     * o cofre ficou pronto; false se a pessoa desistiu (volta à tela inicial).
     */
    private boolean restoreOnFirstRun() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(tr("restore.chooser.title"));
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(tr("backup.chooser.filter"), "*.rvkv"));
        File arquivo = chooser.showOpenDialog(null); // a janela principal ainda não existe
        if (arquivo == null) {
            return false;
        }
        PasswordStorage restaurado = askRestorePassword(arquivo, false);
        if (restaurado == null) {
            return false;
        }
        storage = restaurado;
        AppLog.plain("cofre criado a partir de um backup na primeira execução");
        // Mesmo tratamento do caminho normal: se esta máquina nunca ofereceu
        // a frase de recuperação e o backup não tem uma, oferece agora.
        offerRecoveryPhraseRetrofitIfNeeded();
        return true;
    }

    /**
     * Cria o cofre (createNew) e trata as falhas com mensagem traduzida. Se o
     * passwords.txt antigo não puder ser lido, NADA é criado e ele fica
     * intacto no disco — o app encerra para a pessoa poder resolver (ou
     * mover o arquivo) antes de tentar de novo, sem perder as credenciais.
     */
    private boolean createVault(String password) {
        try {
            storage = PasswordStorage.createNew(password.toCharArray());
            return true;
        } catch (PasswordStorage.LegacyImportException e) {
            AppLog.plain("passwords.txt antigo não pôde ser lido; mantido intacto", e);
            showError(tr("error.legacy.import", e.file().toString(), String.valueOf(e.getMessage())));
        } catch (IOException | RuntimeException e) {
            AppLog.plain("falha ao criar o cofre", e);
            showError(tr("error.vault.create", String.valueOf(e.getMessage())));
        }
        return false;
    }

    /** Texto traduzido para um cofre que existe mas não pôde ser lido. */
    private String vaultFileErrorText(PasswordStorage.VaultFileException e) {
        return switch (e.reason()) {
            case NEWER_VERSION -> tr("error.vault.newer");
            case IO -> tr("error.vault.io", String.valueOf(e.getMessage()));
            default -> tr("error.vault.corrupt");
        };
    }

    /**
     * Logo que um cofre é criado (primeira execução ou upgrade da versão
     * antiga), gera a frase de recuperação já de cara e mostra a tela que
     * obriga a pessoa a parar 5 segundos e marcar "eu guardei isso" antes de
     * seguir — ver showRecoveryPhraseScreen(). Se a janela for fechada sem
     * concluir, a frase já ficou gravada no cofre mesmo assim (inofensivo:
     * ninguém sabe as palavras), mas esta execução do app é encerrada, como
     * as outras etapas de preparação do cofre.
     */
    private boolean offerRecoveryPhraseOnCreation() {
        List<String> phrase = storage.generateRecoveryPhrase();
        UserPreferences.markRecoveryPhraseOffered();
        return showRecoveryPhraseScreen(phrase);
    }

    /**
     * Para cofres que já existiam ANTES desta funcionalidade: a primeira vez
     * que um deles abre depois da atualização, ele nunca passou pela tela da
     * frase — diferente de um cofre criado agora, que já ganha a dele na hora
     * (ver offerRecoveryPhraseOnCreation). UserPreferences.hasOfferedRecoveryPhrase()
     * é exatamente essa verificação: "esta máquina já ofereceu a frase
     * alguma vez?" — se nunca, gera uma e mostra a mesma tela aqui.
     *
     * Diferente da criação, aqui NÃO trava a execução do app se a pessoa
     * fechar sem concluir: o cofre já está normalmente desbloqueado e
     * utilizável, então fechar a tela só significa "deixa pra lá por
     * enquanto" — ela continua disponível a qualquer momento na página
     * Segurança.
     */
    private void offerRecoveryPhraseRetrofitIfNeeded() {
        if (storage == null || storage.hasRecoveryPhrase() || UserPreferences.hasOfferedRecoveryPhrase()) {
            return;
        }
        List<String> phrase = storage.generateRecoveryPhrase();
        UserPreferences.markRecoveryPhraseOffered();
        showRecoveryPhraseScreen(phrase); // resultado ignorado de propósito — ver acima
    }

    /**
     * Tela mostrada toda vez que uma frase de recuperação NOVA é gerada —
     * cofre recém-criado ou geração manual pela página Segurança. Mostra as
     * 10 palavras, oferece imprimir, e só libera "Continuar" depois de 5
     * segundos E da caixinha "eu guardei isso" marcada. As duas condições
     * juntas importam: só o tempo passando é fraco (a maioria espera sem
     * prestar atenção e clica assim que libera) — a caixinha força um gesto
     * deliberado, não só esperar.
     *
     * Depois de "Continuar", pede {@value RecoveryPhraseQuiz#QUESTIONS}
     * palavras de posições sorteadas (askRecoveryWords): marcar a caixinha
     * sem ter guardado é fácil; acertar palavras sorteadas, não. Errou ou
     * quer conferir? "Ver a frase de novo" volta para esta tela.
     *
     * Devolve true se a pessoa concluiu (frase + palavras conferidas); false
     * se fechou a tela da frase (X) sem concluir.
     */
    private boolean showRecoveryPhraseScreen(List<String> words) {
        while (true) {
            if (!showRecoveryPhraseOnce(words)) {
                return false;
            }
            if (askRecoveryWords(words)) {
                return true;
            }
        }
    }

    /**
     * Pede as palavras de {@value RecoveryPhraseQuiz#QUESTIONS} posições
     * sorteadas da frase. true = conferiu; false = a pessoa pediu para ver a
     * frase de novo (botão ou X).
     */
    private boolean askRecoveryWords(List<String> words) {
        List<Integer> positions = RecoveryPhraseQuiz.pickPositions(
                words.size(), RecoveryPhraseQuiz.QUESTIONS, new java.security.SecureRandom());

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(APP_NAME + " - " + tr("recovery.create.title"));
        dialog.setHeaderText(tr("recovery.quiz.header"));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);

        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(8);
        List<TextField> fields = new ArrayList<>();
        for (int i = 0; i < positions.size(); i++) {
            Label label = new Label(tr("recovery.quiz.word", positions.get(i) + 1));
            TextField field = new TextField();
            fields.add(field);
            grid.add(label, 0, i);
            grid.add(field, 1, i);
        }
        Label error = new Label();
        error.getStyleClass().add("error-label");
        error.setWrapText(true);
        error.setMaxWidth(380);
        dialog.getDialogPane().setContent(new VBox(10, grid, error));

        ButtonType confirmType = new ButtonType(tr("recovery.quiz.confirm"), ButtonBar.ButtonData.OK_DONE);
        ButtonType backType = new ButtonType(tr("recovery.quiz.back"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(confirmType, backType);
        Node confirmButton = dialog.getDialogPane().lookupButton(confirmType);
        for (int i = 0; i < fields.size(); i++) {
            Node next = i + 1 < fields.size() ? fields.get(i + 1) : null;
            fields.get(i).setOnAction(e -> {
                if (next != null) {
                    next.requestFocus();
                } else {
                    ((Button) confirmButton).fire();
                }
            });
        }
        confirmButton.addEventFilter(ActionEvent.ACTION, event -> {
            List<String> typed = fields.stream().map(TextField::getText).toList();
            if (!RecoveryPhraseQuiz.check(words, positions, typed)) {
                error.setText(tr("recovery.quiz.wrong"));
                event.consume();
            }
        });
        Platform.runLater(() -> fields.get(0).requestFocus());

        Optional<ButtonType> result = dialog.showAndWait();
        return result.isPresent() && result.get() == confirmType;
    }

    /** A tela da frase em si (5 s + caixinha). true = "Continuar"; false = fechou. */
    private boolean showRecoveryPhraseOnce(List<String> words) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(APP_NAME + " - " + tr("recovery.create.title"));
        dialog.setHeaderText(tr("recovery.create.title"));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);

        Label intro = new Label(tr("recovery.create.intro"));
        intro.setWrapText(true);
        intro.setMaxWidth(440);

        GridPane grid = new GridPane();
        grid.setHgap(24);
        grid.setVgap(6);
        grid.setPadding(new Insets(12));
        grid.getStyleClass().add("detail-card");
        for (int i = 0; i < words.size(); i++) {
            Label num = new Label((i + 1) + ".");
            num.getStyleClass().add("detail-field-label");
            Label word = new Label(words.get(i));
            word.getStyleClass().add("detail-value-mono");
            HBox pair = new HBox(6, num, word);
            grid.add(pair, i / 5, i % 5);
        }

        Label warning = new Label(tr("recovery.create.warning"));
        warning.getStyleClass().add("security-result-pwned");
        warning.setWrapText(true);
        warning.setMaxWidth(440);

        Button printBtn = new Button(tr("recovery.print"));
        printBtn.getStyleClass().add("button-outline");
        printBtn.setOnAction(e -> printRecoveryPhrase(words));

        CheckBox savedCheck = new CheckBox(tr("recovery.confirm.checkbox"));
        savedCheck.setWrapText(true);

        Label waitLabel = new Label();
        waitLabel.getStyleClass().add("field-help");

        VBox content = new VBox(14, intro, grid, warning, printBtn, savedCheck, waitLabel);
        content.setMaxWidth(460);
        dialog.getDialogPane().setContent(content);

        ButtonType continueType = new ButtonType(tr("recovery.continue"), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().add(continueType);
        Node continueButton = dialog.getDialogPane().lookupButton(continueType);
        continueButton.setDisable(true);

        // Trava de 5 segundos: um relógio de 1 em 1 segundo, só pra mostrar a
        // contagem regressiva — parecido com o countdown de bloqueio de
        // tentativas em unlockExistingVault().
        int[] secondsLeft = {5};
        waitLabel.setText(tr("recovery.wait", secondsLeft[0]));
        Timeline countdown = new Timeline(new KeyFrame(Duration.seconds(1), e -> {
            secondsLeft[0]--;
            waitLabel.setText(secondsLeft[0] > 0 ? tr("recovery.wait", secondsLeft[0]) : "");
        }));
        countdown.setCycleCount(5);
        Runnable sync = () -> continueButton.setDisable(secondsLeft[0] > 0 || !savedCheck.isSelected());
        countdown.setOnFinished(e -> sync.run());
        savedCheck.selectedProperty().addListener((o, a, b) -> sync.run());
        countdown.play();

        Optional<ButtonType> result = dialog.showAndWait();
        countdown.stop();
        return result.isPresent() && result.get() == continueType;
    }

    /**
     * Botão "Imprimir / Salvar como PDF" da tela da frase de recuperação.
     *
     * Usa javafx.print — já faz parte do JavaFX, sem biblioteca nova — e o
     * próprio diálogo de impressão do Windows já oferece "Microsoft Print to
     * PDF" como impressora, então dá pra gerar um PDF de verdade sem sair do
     * app nem abrir navegador nenhum. A página impressa é um Node PRÓPRIO,
     * simples e claro (fundo branco, texto preto) — não reaproveita o tema
     * escuro da tela, que gastaria tinta/toner à toa e ficaria estranho em PDF.
     */
    private void printRecoveryPhrase(List<String> words) {
        PrinterJob job = PrinterJob.createPrinterJob();
        if (job == null) {
            showError(tr("recovery.print.unavailable"));
            return;
        }
        if (!job.showPrintDialog(primaryStage)) {
            return; // usuário cancelou o diálogo de impressão
        }
        try {
            Region page = buildRecoveryPrintPage(words);
            // Precisa estar numa Scene para o CSS/layout serem calculados —
            // esta Scene nunca é mostrada, só existe pra isso.
            new Scene(page);
            page.applyCss();
            page.layout();
            boolean ok = job.printPage(page);
            if (ok) {
                job.endJob();
            } else {
                job.cancelJob();
                showError(tr("recovery.print.failed"));
            }
        } catch (RuntimeException e) {
            AppLog.plain("falha ao imprimir a frase de recuperação", e);
            showError(tr("recovery.print.failed"));
        }
    }

    /** Monta a página impressa: fundo branco, texto preto, sem depender do tema do app. */
    private Region buildRecoveryPrintPage(List<String> words) {
        VBox page = new VBox(16);
        page.setStyle("-fx-background-color: white; -fx-padding: 40px;");
        page.setPrefWidth(560);

        Label title = new Label(tr("recovery.print.doc.title"));
        title.setStyle("-fx-font-size: 20px; -fx-font-weight: bold; -fx-text-fill: black;");

        String today = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy").format(java.time.LocalDate.now());
        Label date = new Label(tr("recovery.print.doc.date", today));
        date.setStyle("-fx-text-fill: #333333; -fx-font-size: 12px;");

        Label intro = new Label(tr("recovery.print.doc.intro"));
        intro.setWrapText(true);
        intro.setMaxWidth(480);
        intro.setStyle("-fx-text-fill: black; -fx-font-size: 13px;");

        GridPane grid = new GridPane();
        grid.setHgap(30);
        grid.setVgap(10);
        grid.setPadding(new Insets(10, 0, 10, 0));
        for (int i = 0; i < words.size(); i++) {
            Label line = new Label((i + 1) + ". " + words.get(i));
            line.setStyle("-fx-text-fill: black; -fx-font-family: 'Consolas','Courier New',monospace; -fx-font-size: 15px;");
            grid.add(line, i / 5, i % 5);
        }

        Label footer = new Label(tr("recovery.print.doc.footer"));
        footer.setWrapText(true);
        footer.setMaxWidth(480);
        footer.setStyle("-fx-text-fill: #7a1f1f; -fx-font-size: 12px; -fx-font-weight: bold;");

        page.getChildren().addAll(title, date, intro, grid, footer);
        return page;
    }

    /**
     * Fluxo "Tenho minha frase de recuperação" (link na tela de desbloqueio):
     * pede as 10 palavras, tenta destravar por elas e, se der certo, pede uma
     * senha mestre nova pra concluir — sem a senha nova, o cofre recuperado
     * ainda não tem como ser usado (ver PasswordStorage.RecoveredVault).
     *
     * Devolve true se o cofre ficou pronto pra uso (storage setado).
     */
    private boolean onRecoverWithPhrase() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(APP_NAME + " - " + tr("recovery.unlock.title"));
        dialog.setHeaderText(tr("recovery.unlock.header"));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);

        TextArea phraseField = new TextArea();
        phraseField.setPromptText(tr("recovery.unlock.prompt"));
        phraseField.setWrapText(true);
        phraseField.setPrefRowCount(2);
        Label error = new Label();
        error.getStyleClass().add("error-label");
        dialog.getDialogPane().setContent(new VBox(10, phraseField, error));

        ButtonType okType = new ButtonType(tr("recovery.unlock.button"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);

        // Array de 1 posição só pra poder preencher dentro da lambda abaixo
        // (variável capturada precisa ser efetivamente final).
        PasswordStorage.RecoveredVault[] recoveredHolder = new PasswordStorage.RecoveredVault[1];
        Node okButton = dialog.getDialogPane().lookupButton(okType);
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            List<String> typedWords = RecoveryPhrase.parse(phraseField.getText());
            if (typedWords.size() != RecoveryPhrase.WORD_COUNT) {
                error.setText(tr("recovery.unlock.wordcount", RecoveryPhrase.WORD_COUNT));
                event.consume();
                return;
            }
            try {
                recoveredHolder[0] = PasswordStorage.unlockWithRecoveryPhrase(typedWords);
            } catch (VaultCrypto.WrongPasswordException e) {
                error.setText(tr("recovery.unlock.wrong"));
                event.consume();
            } catch (PasswordStorage.VaultFileException e) {
                AppLog.vault("cofre não pôde ser lido na recuperação", e);
                error.setText(vaultFileErrorText(e));
                event.consume();
            }
        });

        Optional<ButtonType> result = dialog.showAndWait();
        if (result.isEmpty() || result.get() != okType || recoveredHolder[0] == null) {
            return false;
        }

        PasswordStorage.RecoveredVault recovered = recoveredHolder[0];
        int count = recovered.peekEntries().size();
        showInfo(tr("recovery.unlock.title"), tr(count == 1 ? "recovery.found.one" : "recovery.found.other", count));

        String newPassword = askNewMasterPassword();
        if (newPassword == null) {
            return false; // recuperou, mas desistiu da senha nova: não entra no cofre agora
        }
        storage = recovered.finishWithNewMasterPassword(newPassword.toCharArray());
        return true;
    }

    /**
     * A carência do reset venceu: move o cofre para a quarentena e avisa onde
     * os dados ficaram. Depois disto o cofre não existe mais, e o setUpVault()
     * segue para o fluxo de "criar senha mestre nova".
     */
    private void executeScheduledReset() {
        try {
            Path quarantine = VaultReset.executeQuarantine();
            AppLog.plain("cofre movido para a quarentena por reset agendado (senha mestre perdida)");
            Alert alert = new Alert(Alert.AlertType.INFORMATION);
            alert.setTitle(tr("reset.done.title"));
            alert.setHeaderText(tr("reset.done.header"));
            setWrappingContent(alert, tr("reset.done.content", quarantine.toString()));
            applyTheme(alert.getDialogPane());
            loadDialogIcon(alert);
            alert.showAndWait();
        } catch (IOException e) {
            // Não conseguiu mover algum arquivo (bloqueado, permissão): o
            // marcador continua e a próxima abertura tenta de novo.
            AppLog.plain("falha ao mover o cofre para a quarentena no reset", e);
            showError(tr("reset.failed", e.getMessage()));
        }
    }

    /**
     * Diálogo mostrado na abertura enquanto há um reset AGENDADO mas ainda
     * dentro da carência. Devolve true para MANTER o reset, false para
     * cancelá-lo (quem lembrou a senha mestre).
     */
    private boolean keepScheduledReset(Instant scheduledAt) {
        Alert alert = new Alert(Alert.AlertType.WARNING);
        alert.setTitle(tr("reset.pending.title"));
        alert.setHeaderText(tr("reset.pending.header", VaultReset.formatWhen(scheduledAt)));
        setWrappingContent(alert, tr("reset.pending.content"));
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);

        ButtonType keepType = new ButtonType(tr("reset.pending.keep"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(tr("reset.pending.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(cancelType, keepType);

        Optional<ButtonType> result = alert.showAndWait();
        // Fechar no X (result vazio) = cancelar o reset: sempre a favor de
        // quem ainda tem os dados.
        return result.isPresent() && result.get() == keepType;
    }

    /**
     * Confirmação para AGENDAR o reset: aviso do que será apagado + digitar a
     * frase de confirmação. Devolve true só se o usuário digitou a frase certa
     * e confirmou.
     */
    private enum ResetChoice { RESET, USE_PHRASE, CANCEL }

    /**
     * Confirmação do reset. Antes de tudo, compara as duas saídas para quem
     * esqueceu a senha mestre — recuperar pela frase MANTÉM as senhas;
     * redefinir APAGA — e, se este cofre tem uma frase configurada, oferece
     * usá-la ali mesmo (é o momento em que alguém pode escolher errado).
     */
    private ResetChoice confirmScheduleReset() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(tr("reset.confirm.title"));
        dialog.setHeaderText(tr("reset.confirm.header"));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);
        boolean hasPhrase = PasswordStorage.vaultFileHasRecoveryPhrase();

        Label compare = new Label(tr("reset.confirm.compare"));
        compare.setWrapText(true);
        compare.setMaxWidth(420);
        Label phraseNote = new Label(tr(hasPhrase ? "reset.confirm.has.phrase" : "reset.confirm.no.phrase"));
        phraseNote.setWrapText(true);
        phraseNote.setMaxWidth(420);
        phraseNote.getStyleClass().add(hasPhrase ? "changepw-warning" : "field-help");

        String phrase = tr("reset.confirm.phrase");
        Label prompt = new Label(tr("reset.confirm.prompt", phrase));
        prompt.setWrapText(true);
        prompt.setMaxWidth(360);
        TextField confirmField = new TextField();
        confirmField.setPromptText(phrase);
        Label error = new Label();
        error.getStyleClass().add("error-label");
        dialog.getDialogPane().setContent(new VBox(10, compare, phraseNote, new Separator(), prompt, confirmField, error));

        ButtonType okType = new ButtonType(tr("reset.confirm.button"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        ButtonType phraseType = new ButtonType(tr("reset.confirm.use.phrase"), ButtonBar.ButtonData.LEFT);
        if (hasPhrase) {
            dialog.getDialogPane().getButtonTypes().add(phraseType);
        }
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);

        Node okButton = dialog.getDialogPane().lookupButton(okType);
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            if (!confirmField.getText().trim().equalsIgnoreCase(phrase)) {
                error.setText(tr("reset.confirm.mismatch", phrase));
                event.consume();
            }
        });

        ButtonType result = dialog.showAndWait().orElse(cancelType);
        if (result == okType) {
            return ResetChoice.RESET;
        }
        return result == phraseType ? ResetChoice.USE_PHRASE : ResetChoice.CANCEL;
    }

    /** Aviso "reset agendado para tal data" logo depois de agendar. */
    private void showResetScheduled(Instant scheduledAt) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle(tr("reset.scheduled.title"));
        alert.setHeaderText(tr("reset.scheduled.header", VaultReset.formatWhen(scheduledAt)));
        setWrappingContent(alert, tr("reset.scheduled.content"));
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        alert.showAndWait();
    }

    /**
     * Janela de desbloqueio: tenta abrir o cofre com a senha digitada.
     *
     * Diferente da versão anterior, aqui não há conferência contra um hash
     * guardado à parte — a tentativa de abrir o cofre É a conferência. Se
     * der certo, o storage já fica pronto para uso; se a senha estiver
     * errada, o evento é consumido e a janela continua aberta.
     *
     * É também neste ponto que um cofre em formato antigo é convertido para
     * o Argon2id (ver PasswordStorage.unlock), então a primeira abertura
     * depois da atualização demora alguns instantes a mais.
     */
    private boolean unlockExistingVault() {
        UnlockThrottle throttle = new UnlockThrottle();
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(APP_NAME);
        dialog.setHeaderText(null);
        dialog.getDialogPane().getStyleClass().add("unlock-dialog");
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);
        UnlockPane view = new UnlockPane(this::tr);
        dialog.getDialogPane().setContent(view);

        // A cancel button type is required for native X/Escape dismissal.
        // Its node stays hidden: the only visible primary action is in the view.
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().add(cancelType);
        Node cancelButton = dialog.getDialogPane().lookupButton(cancelType);
        cancelButton.setVisible(false);
        cancelButton.setManaged(false);
        Node buttonBar = dialog.getDialogPane().lookup(".button-bar");
        if (buttonBar != null) {
            buttonBar.setVisible(false);
            buttonBar.setManaged(false);
        }
        dialog.setOnCloseRequest(e -> {
            // Unlock may migrate an old file. Wait for that operation to finish.
            if (view.isBusy()) {
                e.consume();
            }
        });
        dialog.getDialogPane().getScene().getWindow().addEventFilter(
                javafx.stage.WindowEvent.WINDOW_CLOSE_REQUEST, e -> {
                    if (view.isBusy()) {
                        e.consume();
                    }
                });
        dialog.getDialogPane().addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                dialog.close();
                e.consume();
            }
        });
        view.recoveryLink().setOnAction(e -> {
            if (onRecoverWithPhrase()) {
                dialog.close();
            }
        });
        view.helpLink().setOnAction(e -> {
            ResetChoice choice = showUnlockHelp(dialog);
            if (choice == ResetChoice.USE_PHRASE && onRecoverWithPhrase()) {
                dialog.close();
            } else if (choice == ResetChoice.RESET) {
                ResetChoice confirmation = confirmScheduleReset();
                if (confirmation == ResetChoice.USE_PHRASE && onRecoverWithPhrase()) {
                    dialog.close();
                } else if (confirmation == ResetChoice.RESET) {
                    Instant when = VaultReset.schedule();
                    showResetScheduled(when);
                    dialog.close();
                }
            }
        });

        Timeline countdown = new Timeline();
        countdown.setCycleCount(Animation.INDEFINITE);
        Runnable atualizarEstado = () -> {
            long faltando = throttle.remainingBlockSeconds();
            boolean travado = faltando > 0;
            view.setThrottled(travado);
            if (travado) {
                view.setFeedback(tr("error.locked", UnlockThrottle.formatSeconds(faltando)));
            } else {
                countdown.stop();
                if (throttle.remainingAttempts() < UnlockThrottle.MAX_ATTEMPTS) {
                    view.setFeedback(tr("error.master.wrong.attempts", throttle.remainingAttempts()));
                }
                view.focusPassword();
            }
        };
        countdown.getKeyFrames().add(new KeyFrame(Duration.seconds(1), e -> atualizarEstado.run()));
        atualizarEstado.run();
        if (throttle.isBlocked()) {
            countdown.play();
        }
        view.submitButton().setOnAction(event -> {
            if (view.isBusy() || throttle.isBlocked()) {
                atualizarEstado.run();
                return;
            }
            char[] typed = view.password();
            if (typed.length == 0) {
                view.setFeedback(tr("error.master.empty"));
                view.focusPassword();
                return;
            }
            view.setFeedback("");
            view.setBusy(true);
            javafx.concurrent.Task<PasswordStorage> task = new javafx.concurrent.Task<>() {
                @Override
                protected PasswordStorage call() throws Exception {
                    try {
                        return PasswordStorage.unlock(typed);
                    } finally {
                        java.util.Arrays.fill(typed, '\0');
                    }
                }
            };
            task.setOnSucceeded(e -> {
                storage = task.getValue();
                throttle.registerSuccess();
                view.setBusy(false);
                dialog.close();
            });
            task.setOnFailed(e -> {
                view.setBusy(false);
                Throwable failure = task.getException();
                if (failure instanceof VaultCrypto.WrongPasswordException) {
                    view.clearPassword();
                    if (throttle.registerFailure() > 0) {
                        countdown.playFromStart();
                    }
                    atualizarEstado.run();
                } else if (failure instanceof PasswordStorage.VaultFileException fileFailure) {
                    AppLog.vault("cofre não pôde ser lido no desbloqueio", fileFailure);
                    view.setFeedback(vaultFileErrorText(fileFailure));
                    view.focusPassword();
                } else {
                    AppLog.vault("falha ao desbloquear o cofre", failure);
                    view.setFeedback(tr("unlock.error.failed"));
                    view.focusPassword();
                }
            });
            Thread worker = new Thread(task, "vault-unlock");
            worker.setDaemon(true);
            worker.start();
        });
        dialog.setOnShown(e -> view.focusPassword());
        try {
            dialog.showAndWait();
        } finally {
            countdown.stop();
            view.clearPassword();
        }
        return storage != null;
    }

    /** Explain recovery first; resetting still requires the existing confirmation. */
    private ResetChoice showUnlockHelp(Dialog<?> unlockDialog) {
        Dialog<ButtonType> help = new Dialog<>();
        help.initOwner(unlockDialog.getDialogPane().getScene().getWindow());
        help.setTitle(tr("unlock.help"));
        help.setHeaderText(tr("unlock.help.title"));
        applyTheme(help.getDialogPane());
        loadDialogIcon(help);
        Label recovery = new Label(tr("unlock.help.recovery"));
        Label reset = new Label(tr("unlock.help.reset"));
        for (Label label : new Label[]{recovery, reset}) {
            label.setWrapText(true);
            label.setMaxWidth(400);
        }
        VBox content = new VBox(16, recovery, reset);
        content.getStyleClass().add("unlock-help-content");
        help.getDialogPane().setContent(content);
        ButtonType phraseType = new ButtonType(tr("unlock.recovery"), ButtonBar.ButtonData.LEFT);
        ButtonType resetType = new ButtonType(tr("unlock.help.reset.action"), ButtonBar.ButtonData.OTHER);
        ButtonType backType = new ButtonType(tr("unlock.help.back"), ButtonBar.ButtonData.CANCEL_CLOSE);
        help.getDialogPane().getButtonTypes().addAll(phraseType, resetType, backType);
        ButtonType result = help.showAndWait().orElse(backType);
        if (result == phraseType) {
            return ResetChoice.USE_PHRASE;
        }
        return result == resetType ? ResetChoice.RESET : ResetChoice.CANCEL;
    }

    /**
     * Janela da primeira execução: pede para o usuário criar uma senha mestre
     * (digitada duas vezes, para evitar erro de digitação). Devolve a senha
     * escolhida, ou null se o usuário fechar a janela sem cadastrar.
     */
    private String askNewMasterPassword() {
        return askNewMasterPassword(null);
    }

    /**
     * restoreRequested != null: primeira execução — mostra também o botão
     * "Restaurar de um backup"; clicar nele fecha a janela, devolve null e
     * marca restoreRequested[0] = true.
     */
    private String askNewMasterPassword(boolean[] restoreRequested) {
        // Dialog<String> é uma janela modal (trava o resto do app até fechar)
        // que devolve um valor do tipo String quando o usuário confirma.
        Dialog<String> dialog = new Dialog<>();
        dialog.setTitle(APP_NAME + " - " + tr("setup.title"));
        dialog.setHeaderText(tr("setup.header"));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);

        PasswordField pass1 = new PasswordField();
        pass1.setPromptText(tr("prompt.master"));
        PasswordField pass2 = new PasswordField();
        pass2.setPromptText(tr("prompt.master.confirm"));
        Label error = new Label();
        error.getStyleClass().add("error-label");
        error.setWrapText(true);
        error.setMaxWidth(380);
        VBox content = new VBox(10, pass1, masterStrengthMeter(pass1), pass2, error);
        dialog.getDialogPane().setContent(content);

        ButtonType okType = new ButtonType(tr("button.register"), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().add(okType);
        ButtonType restoreType = new ButtonType(tr("setup.restore"), ButtonBar.ButtonData.LEFT);
        if (restoreRequested != null) {
            // Com dois botões, o X só fecha se houver um de "cancelar" (regra
            // do Dialog do JavaFX); sem ele, a janela inicial não fecharia.
            dialog.getDialogPane().getButtonTypes().addAll(restoreType,
                    new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE));
            Label restoreHint = new Label(tr("setup.restore.hint"));
            restoreHint.setWrapText(true);
            restoreHint.setMaxWidth(380);
            restoreHint.getStyleClass().add("field-help");
            content.getChildren().add(restoreHint);
        }

        // Enter na 1ª senha vai para a confirmação; Enter na confirmação
        // dispara "Cadastrar".
        pass1.setOnAction(e -> pass2.requestFocus());
        pass2.setOnAction(e -> ((Button) dialog.getDialogPane().lookupButton(okType)).fire());

        // Isso aqui é o "truque" pra VALIDAR antes de deixar a janela fechar:
        // pegamos o botão real (Node) que representa okType e adicionamos um
        // "filtro" de evento. Se chamarmos event.consume(), o clique é
        // cancelado e a janela continua aberta — é assim que mostramos o erro
        // sem fechar o diálogo.
        Node okButton = dialog.getDialogPane().lookupButton(okType);
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            String p1 = pass1.getText();
            String p2 = pass2.getText();
            String problem = masterPolicyProblem(p1);
            if (problem != null) {
                error.setText(problem);
                event.consume();
            } else if (!p1.equals(p2)) {
                error.setText(tr("error.master.mismatch"));
                event.consume();
            }
        });

        // resultConverter decide o que o showAndWait() vai devolver quando a
        // janela fechar, dependendo de qual botão foi clicado.
        dialog.setResultConverter(bt -> {
            if (bt == restoreType && restoreRequested != null) {
                restoreRequested[0] = true;
            }
            return bt == okType ? pass1.getText() : null;
        });
        Optional<String> result = dialog.showAndWait(); // bloqueia até o usuário fechar a janela
        return result.orElse(null);
    }

    /**
     * Regras para uma senha mestre NOVA (MasterPasswordPolicy): devolve o
     * erro traduzido, ou null se ela pode ser usada. Abrir um cofre existente
     * nunca passa por aqui — senhas antigas curtas continuam valendo.
     */
    private String masterPolicyProblem(String candidate) {
        return switch (MasterPasswordPolicy.check(candidate)) {
            case OK -> null;
            case EMPTY -> tr("error.master.empty");
            case TOO_SHORT -> tr("error.master.short", MasterPasswordPolicy.MIN_LENGTH);
            case COMMON -> tr("error.master.common");
            case TOO_WEAK -> tr("error.master.weak");
        };
    }

    /**
     * Medidor ao vivo para os diálogos de senha mestre nova: barra + nível +
     * a regra ("mínimo de 12 caracteres, nada comum"). Não guarda a senha em
     * lugar nenhum — só lê o campo a cada tecla.
     */
    private Region masterStrengthMeter(PasswordField field) {
        ProgressBar bar = new ProgressBar(0);
        bar.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(bar, Priority.ALWAYS);
        Label level = new Label();
        level.setMinWidth(90);
        Label rule = new Label(tr("master.rule", MasterPasswordPolicy.MIN_LENGTH));
        rule.setWrapText(true);
        rule.setMaxWidth(380);
        rule.getStyleClass().add("field-help");
        Runnable refresh = () -> {
            PasswordStrengthEvaluator.Result r = strengthEvaluator.evaluate(field.getText());
            bar.setProgress(r.fraction());
            bar.setStyle("-fx-accent: " + r.color() + ";");
            level.setText(strengthLevelText(r.level()));
            level.setStyle("-fx-text-fill: " + r.color() + ";");
        };
        field.textProperty().addListener((o, a, b) -> refresh.run());
        refresh.run();
        HBox row = new HBox(10, bar, level);
        row.setAlignment(Pos.CENTER_LEFT);
        return new VBox(4, row, rule);
    }

    /**
     * "Trocar senha mestre" (página Segurança): senha atual + nova duas
     * vezes, com as mesmas regras da criação. Reembrulha a MESMA chave do
     * cofre (PasswordStorage.changeMasterPassword): credenciais e frase de
     * recuperação ficam como estão. A tela avisa que backups .rvkv JÁ feitos
     * continuam abrindo com a senha ANTIGA e oferece fazer um backup novo.
     */
    private void onChangeMasterPassword() {
        if (storage == null) {
            return;
        }
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(tr("security.changepw.title"));
        dialog.setHeaderText(tr("security.changepw.title"));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);

        PasswordField current = new PasswordField();
        current.setPromptText(tr("security.changepw.current"));
        PasswordField pass1 = new PasswordField();
        pass1.setPromptText(tr("security.changepw.new"));
        PasswordField pass2 = new PasswordField();
        pass2.setPromptText(tr("security.changepw.confirm"));
        Label backupWarning = new Label(tr("security.changepw.backup.warning"));
        backupWarning.setWrapText(true);
        backupWarning.setMaxWidth(380);
        backupWarning.getStyleClass().add("changepw-warning");
        Label error = new Label();
        error.getStyleClass().add("error-label");
        error.setWrapText(true);
        error.setMaxWidth(380);
        VBox content = new VBox(10, current, pass1, masterStrengthMeter(pass1), pass2, backupWarning, error);
        dialog.getDialogPane().setContent(content);

        ButtonType okType = new ButtonType(tr("security.changepw.action"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);
        Node okButton = dialog.getDialogPane().lookupButton(okType);
        current.setOnAction(e -> pass1.requestFocus());
        pass1.setOnAction(e -> pass2.requestFocus());
        pass2.setOnAction(e -> ((Button) okButton).fire());

        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            String p1 = pass1.getText();
            String problem = masterPolicyProblem(p1);
            if (problem != null) {
                error.setText(problem);
                event.consume();
                return;
            }
            if (!p1.equals(pass2.getText())) {
                error.setText(tr("error.master.mismatch"));
                event.consume();
                return;
            }
            char[] typedCurrent = current.getText().toCharArray();
            char[] typedNew = p1.toCharArray();
            try {
                if (storage.matchesPassword(typedNew)) {
                    error.setText(tr("security.changepw.same"));
                    event.consume();
                    return;
                }
                storage.changeMasterPassword(typedCurrent, typedNew);
                AppLog.plain("senha mestre trocada");
            } catch (VaultCrypto.WrongPasswordException ex) {
                error.setText(tr("error.master.wrong"));
                event.consume();
            } catch (IOException ex) {
                AppLog.vault("troca de senha mestre não gravada", ex);
                error.setText(tr("security.changepw.failed"));
                event.consume();
            } finally {
                java.util.Arrays.fill(typedCurrent, '\0');
                java.util.Arrays.fill(typedNew, '\0');
            }
        });

        Optional<ButtonType> result = dialog.showAndWait();
        // Os campos guardam a senha como String (imutável, não dá para zerar);
        // limpar tira ao menos a referência dos controles.
        current.clear();
        pass1.clear();
        pass2.clear();
        if (result.isEmpty() || result.get() != okType) {
            return;
        }
        UserPreferences.markBackupPendingIfNeeded();
        // Com o backup automático ligado, a cópia mais nova da pasta passa a
        // ser uma que abre com a senha NOVA — sem esperar o próximo bloqueio.
        String autoNote = autoBackupAfterAccessChange();
        Alert done = new Alert(Alert.AlertType.CONFIRMATION);
        applyTheme(done.getDialogPane());
        loadDialogIcon(done);
        done.setTitle(tr("security.changepw.title"));
        done.setHeaderText(tr("security.changepw.done.header"));
        setWrappingContent(done, tr("security.changepw.done.body") + (autoNote.isEmpty() ? "" : "\n\n" + autoNote));
        ButtonType backupNow = new ButtonType(tr("security.changepw.backup.now"), ButtonBar.ButtonData.OK_DONE);
        ButtonType later = new ButtonType(tr("security.changepw.backup.later"), ButtonBar.ButtonData.CANCEL_CLOSE);
        done.getButtonTypes().setAll(backupNow, later);
        if (done.showAndWait().orElse(later) == backupNow) {
            onBackup();
        }
    }

    /**
     * Janela mostrada toda vez que o app abre (a partir da segunda execução):
     * pede a senha mestre no caminho LEGADO: quando ainda existe master.key
     * mas o cofre criptografado não foi criado (usuário vindo de uma versão
     * bem antiga do app). Devolve a senha digitada, ou null se cancelar.
     *
     * Só aqui o master.key ainda é consultado, porque não existe cofre para
     * validar a senha. Logo depois disso ele é apagado.
     */
    private String askLegacyMasterPassword() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(APP_NAME);
        dialog.setHeaderText(tr("unlock.header"));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);

        PasswordField field = new PasswordField();
        field.setPromptText(tr("prompt.master"));
        Label error = new Label();
        error.getStyleClass().add("error-label");
        VBox content = new VBox(10, field, error);
        dialog.getDialogPane().setContent(content);

        ButtonType okType = new ButtonType(tr("button.open"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);

        Node okButton = dialog.getDialogPane().lookupButton(okType);
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            if (!masterPasswordService.verify(field.getText())) {
                error.setText(tr("error.master.wrong"));
                event.consume(); // cancela o clique: a janela continua aberta
            }
        });

        Optional<ButtonType> result = dialog.showAndWait();
        return (result.isPresent() && result.get() == okType) ? field.getText() : null;
    }

    /**
     * Mostra a janela "digite a senha mestre" usada antes de revelar uma senha.
     * Devolve true só se a senha digitada bater com a cadastrada.
     *
     * Sim, isso é redundante com o desbloqueio da abertura — e é de propósito:
     * protege o caso de o app ficar aberto e sem supervisão, para que ninguém
     * consiga ver as senhas apenas clicando em "Ver senha".
     */
    private boolean askMasterPassword() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(tr("confirm.title"));
        dialog.setHeaderText(tr("confirm.header"));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);

        PasswordField field = new PasswordField();
        field.setPromptText(tr("prompt.master"));
        Label error = new Label();
        error.getStyleClass().add("error-label");
        VBox content = new VBox(10, field, error);
        dialog.getDialogPane().setContent(content);

        ButtonType okType = new ButtonType(tr("button.confirm"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);

        // Mesmo truque do askNewMasterPassword(): se a senha estiver errada,
        // consumimos o evento e a janela continua aberta mostrando o erro.
        Node okButton = dialog.getDialogPane().lookupButton(okType);
        field.setOnAction(e -> ((Button) okButton).fire()); // Enter confirma
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            char[] typed = field.getText().toCharArray();
            try {
                // Compara com a chave que abriu o cofre, em vez de conferir
                // contra um hash guardado à parte (o antigo master.key).
                if (!storage.matchesPassword(typed)) {
                    error.setText(tr("error.master.wrong"));
                    event.consume();
                }
            } finally {
                java.util.Arrays.fill(typed, '\0');
            }
        });

        Optional<ButtonType> result = dialog.showAndWait();
        return result.isPresent() && result.get() == okType;
    }

    /** Aplica o mesmo tema escuro (style.css) em janelas de diálogo/alerta. */
    private void applyTheme(Scene targetScene) {
        targetScene.getStylesheets().setAll(getClass().getResource("/style.css").toExternalForm());
        if (!darkMode) {
            targetScene.getStylesheets().add(getClass().getResource("/light.css").toExternalForm());
        }
    }

    private void applyTheme(DialogPane pane) {
        pane.getStylesheets().setAll(getClass().getResource("/style.css").toExternalForm());
        if (!darkMode) {
            pane.getStylesheets().add(getClass().getResource("/light.css").toExternalForm());
        }
    }

    /**
     * Substitui alert.setContentText(texto) nos Alerts do app.
     *
     * O Label padrão que setContentText() cria não quebra linha dentro da
     * largura inicial calculada para o diálogo — textos mais longos (o aviso
     * de senha duplicada, por exemplo) apareciam cortados com "..." em vez de
     * ocupar mais de uma linha. Um Label próprio, com wrapText ligado e uma
     * largura máxima definida, resolve isso.
     *
     * A classe "content" é a mesma que o Label padrão do Alert receberia —
     * é o que faz a regra ".dialog-pane .content.label" do CSS (cor do texto
     * no tema claro/escuro) continuar valendo igual.
     */
    private void setWrappingContent(Alert alert, String text) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMaxWidth(360);
        label.getStyleClass().add("content");
        alert.getDialogPane().setContent(label);
    }

    /** Atalho pra mostrar uma janelinha de erro simples, já com o tema aplicado. */
    private void showError(String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        setWrappingContent(alert, message);
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        alert.showAndWait();
    }

    /** Igual a showInfo, mas com ícone de aviso. */
    private void showWarning(String header, String message) {
        Alert alert = new Alert(Alert.AlertType.WARNING);
        alert.setHeaderText(header);
        setWrappingContent(alert, message);
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        alert.showAndWait();
    }

    /** Atalho pra mostrar uma janelinha informativa simples, já com o tema aplicado. */
    private void showInfo(String header, String message) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setHeaderText(header);
        setWrappingContent(alert, message);
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        alert.showAndWait();
    }

    /**
     * Ponto de entrada "de verdade" do programa (o que o Java chama primeiro).
     * launch(args) é um método herdado de Application que prepara o motor
     * gráfico do JavaFX e, quando tudo está pronto, chama o nosso start(stage).
     */
    public static void main(String[] args) {
        // Liga o log de diagnóstico antes de tudo, para capturar até falhas
        // que aconteçam na preparação da janela. É idempotente e não lança.
        AppLog.init();
        launch(args);
    }
}
