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
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;
import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.service.AppLog;
import com.revolkov.vault.service.BrandIcons;
import com.revolkov.vault.service.CsvParser;
import com.revolkov.vault.service.MasterPasswordService;
import com.revolkov.vault.service.PasswordGenerator;
import com.revolkov.vault.service.PasswordStorage;
import com.revolkov.vault.service.PasswordStrengthEvaluator;
import com.revolkov.vault.service.PwnedPasswordsClient;
import com.revolkov.vault.service.RecoveryPhrase;
import com.revolkov.vault.service.TrialGate;
import com.revolkov.vault.service.UnlockThrottle;
import com.revolkov.vault.service.UserPreferences;
import com.revolkov.vault.service.VaultCrypto;
import com.revolkov.vault.service.VaultImporter;
import com.revolkov.vault.service.VaultImporter.Field;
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

    // Guarda quais credenciais o usuário já revelou (clicou em "Ver senha" e
    // digitou a senha mestre certa) durante essa sessão do app, para que a
    // tabela mostre a senha em texto puro só para essas linhas.
    // Usamos IdentityHashMap (via newSetFromMap) porque queremos comparar os
    // objetos por IDENTIDADE (é exatamente esse objeto na memória?) e não por
    // igualdade de conteúdo — assim, duas senhas iguais mas de linhas diferentes
    // não seriam confundidas.
    private final Set<PasswordEntry> revealedEntries = Collections.newSetFromMap(new IdentityHashMap<>());

    // Resultado da verificação de vazamentos por credencial, só nesta sessão:
    // ausente = não verificada; 0 = limpa; >0 = quantas vezes apareceu.
    private final Map<PasswordEntry, Long> leakCounts = new IdentityHashMap<>();

    // Auto-lock por inatividade (ver armIdleLock / autoLock).
    private javafx.animation.Timeline idleTick;
    private long idleDeadline;
    private int autoLockMinutes;
    // Preferência "mostrar a conta na lista" (ver Configurações e credentialCell).
    private boolean showAccountInList = UserPreferences.loadShowAccountInList();
    private boolean idleFiltersInstalled;
    private Label autoLockLabel;

    // Último resultado da verificação de vazamentos, para reexibir na página
    // "Segurança" mesmo depois de navegar para fora e voltar.
    private Label securityResult;
    private String lastLeakResult = "";
    private boolean lastLeakResultPwned;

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
    private ProgressBar strengthBar;
    private Label strengthLabel;
    private boolean passwordVisible;
    private CheckBox upperCheck;
    private CheckBox lowerCheck;
    private CheckBox numberCheck;
    private CheckBox symbolCheck;
    private Spinner<Integer> lengthSpinner;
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
    // Timer de 5 minutos que limpa a senha copiada da área de transferência.
    // É um campo (não uma variável local) para que copiar uma senha NOVA
    // cancele o timer da senha ANTERIOR, em vez de deixar vários rodando.
    private PauseTransition clipboardClearTimer;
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
            Alert alert = new Alert(Alert.AlertType.INFORMATION);
            alert.setTitle(APP_NAME);
            alert.setHeaderText(tr("trial.expired.header"));
            setWrappingContent(alert, tr("trial.expired.content"));
            applyTheme(alert.getDialogPane());
            loadDialogIcon(alert);
            alert.showAndWait();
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
        // o resumo de senhas duplicadas só aparece na barra de status (é uma
        // sugestão de higiene, não um risco iminente — um popup a cada
        // abertura do app enquanto o usuário não resolver seria irritante).
        checkBackupReminder();
        checkDuplicatePasswordsOnStartup();
        maybeRunScheduledLeakCheck();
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
        long last = UserPreferences.loadLastLeakCheckAt();
        long daysSince = last == 0
                ? Long.MAX_VALUE
                : java.time.Duration.ofMillis(System.currentTimeMillis() - last).toDays();
        if (daysSince >= intervalDays) {
            runLeakCheck(List.copyOf(entries));
        }
    }

    /**
     * Lembrete de backup: se existe alguma credencial nova desde o último
     * backup e já se passaram 30 dias sem um backup novo, avisa uma vez por
     * abertura do app.
     *
     * IMPORTANTE (escopo desta verificação): o gatilho é "uma credencial NOVA
     * foi adicionada" (ver onSave() e UserPreferences.markBackupPendingIfNeeded),
     * não qualquer alteração — editar ou excluir uma credencial existente não
     * reinicia essa contagem.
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
     * estiver repetida entre contas diferentes, mostra um resumo discreto na
     * barra de status (não bloqueia nada, é só um alerta amigável).
     */
    private void checkDuplicatePasswordsOnStartup() {
        Map<String, List<PasswordEntry>> grupos = findDuplicatePasswordGroups();
        if (grupos.isEmpty()) {
            return;
        }
        int totalContas = grupos.values().stream().mapToInt(List::size).sum();
        setStatus(tr("status.duplicates.found", totalContas), false);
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
        shell.setBottom(statusBar);

        scene = new Scene(shell, width, height);
        applyTheme(scene);

        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.F, KeyCombination.CONTROL_DOWN),
                () -> { if (searchField != null) searchField.requestFocus(); });
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.F1), this::onShortcuts);
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.L, KeyCombination.CONTROL_DOWN), this::lockVault);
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
                navButton("backup", "💾", tr("nav.backup")));

        Region spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);

        VBox bottomNav = new VBox(4,
                navButton("settings", "⚙", tr("nav.settings")),
                navButton("help", "❓", tr("nav.help")));

        Button lockBtn = new Button("🔒   " + tr("nav.lock"));
        lockBtn.getStyleClass().add("nav-lock");
        lockBtn.setMaxWidth(Double.MAX_VALUE);
        lockBtn.setOnAction(e -> lockVault());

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
                pageSubtitle.setText(vaultCountText(entries.size()));
                primaryAction.setText(tr("vault.new"));
                primaryAction.setOnAction(e -> startNewCredential());
                pageHost.setCenter(buildVaultView());
            }
            case "security" -> pageOf(tr("nav.security"), "", buildSecurityPage());
            case "backup" -> pageOf(tr("nav.backup"), "", buildBackupPage());
            case "settings" -> pageOf(tr("nav.settings"), "", buildSettingsPage());
            case "help" -> pageOf(tr("nav.help"), "", buildHelpPage());
            default -> { }
        }
    }

    /** "1 credencial" / "N credenciais" — plural simples. */
    private String vaultCountText(int n) {
        return tr(n == 1 ? "vault.count.one" : "vault.count.other", n);
    }

    private void pageOf(String title, String subtitle, Region body) {
        pageTitle.setText(title);
        pageSubtitle.setText(subtitle);
        ScrollPane sp = new ScrollPane(body);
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
        searchField.textProperty().addListener((o, a, t) -> {
            String q = t == null ? "" : t.trim().toLowerCase();
            filteredEntries.setPredicate(en -> q.isEmpty()
                    || en.getService().toLowerCase().contains(q)
                    || en.getAccount().toLowerCase().contains(q)
                    || en.getUrl().toLowerCase().contains(q));
        });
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

        vaultListCol = new VBox(10, new HBox(8, searchField, sortCombo), credentialList);
        VBox.setVgrow(credentialList, Priority.ALWAYS);
        vaultListCol.getStyleClass().add("list-column");
        vaultListCol.setPrefWidth(340);
        vaultListCol.setMinWidth(260);

        detailArea = new StackPane();
        detailArea.getStyleClass().add("detail-area");
        HBox.setHgrow(detailArea, Priority.ALWAYS);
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
                Region mono = avatarNode(e, "monogram", 34);
                Label name = new Label(e.getService());
                name.getStyleClass().add("cell-name");
                VBox texts = new VBox(1, name);
                if (showAccountInList) {
                    Label acc = new Label(e.getAccount());
                    acc.getStyleClass().add("cell-account");
                    texts.getChildren().add(acc);
                }
                texts.setAlignment(Pos.CENTER_LEFT);
                HBox row = new HBox(10, mono, texts);
                row.setAlignment(Pos.CENTER_LEFT);
                setGraphic(row);
                setText(null);
            }
        };
    }

    private void renderDetail(PasswordEntry e) {
        if (detailArea == null) {
            return;
        }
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
        Region mono = avatarNode(e, "detail-monogram", 48);
        Label title = new Label(e.getService());
        title.getStyleClass().add("detail-title");
        Label kind = new Label(tr("detail.kind"));
        kind.getStyleClass().add("detail-kind");
        Region hsp = new Region();
        HBox.setHgrow(hsp, Priority.ALWAYS);
        Button editBtn = new Button(tr("edit.short"));
        editBtn.getStyleClass().add("button-outline");
        editBtn.setOnAction(a -> onEdit());
        MenuButton more = new MenuButton(tr("detail.more"));
        more.getStyleClass().add("detail-more");
        MenuItem miDup = new MenuItem(tr("detail.duplicate"));
        miDup.setOnAction(a -> duplicateSelected());
        MenuItem miDel = new MenuItem(tr("delete.short"));
        miDel.setOnAction(a -> onDelete());
        more.getItems().addAll(miDup, miDel);
        HBox head = new HBox(12, mono, new VBox(2, title, kind), hsp, editBtn, more);
        head.setAlignment(Pos.CENTER_LEFT);

        boolean revealed = revealedEntries.contains(e);
        Label pwVal = new Label(revealed ? e.getPassword() : MASKED_PASSWORD);
        pwVal.getStyleClass().add(revealed ? "detail-value-mono" : "detail-value");
        Button eye = new Button(tr(revealed ? "hide" : "reveal"));
        eye.getStyleClass().add("button-outline");
        eye.setOnAction(a -> onReveal());
        Button copyPw = new Button(tr("detail.copy.password"));
        copyPw.getStyleClass().add("button-outline");
        copyPw.setOnAction(a -> onCopy(e));

        Button copyAcc = new Button(tr("copy.login"));
        copyAcc.getStyleClass().add("button-outline");
        copyAcc.setOnAction(a -> copyToClipboard(e.getAccount(), tr("status.login.copied"), false));

        VBox card = new VBox(
                detailRow(tr("account"), e.getAccount(), copyAcc),
                new Separator(),
                detailRowNode(tr("password"), pwVal, eye, copyPw),
                new Separator(),
                detailRow(tr("url"), e.getUrl().isBlank() ? "—" : e.getUrl(),
                        e.getUrl().isBlank() ? null : outlineButton(tr("open"), () -> openExternal(e.getUrl()))));
        card.getStyleClass().add("detail-card");

        VBox body = new VBox(16, head, card);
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
        Long leakCount = leakCounts.get(e);
        Label leak = new Label("🛡  " + (leakCount == null
                ? tr("detail.leak.none")
                : leakCount == 0 ? tr("detail.leak.clean") : tr("detail.leak.pwned", leakCount)));
        leak.getStyleClass().add(leakCount != null && leakCount > 0 ? "detail-leak-pwned" : "detail-leak");
        body.getChildren().add(leak);
        body.getStyleClass().add("detail-body");

        ScrollPane sp = new ScrollPane(body);
        sp.setFitToWidth(true);
        sp.getStyleClass().add("page-scroll");
        return sp;
    }

    /**
     * Uma linha "rótulo — valor — [ações]" do cartão de detalhes. Todas as
     * linhas partilham o mesmo esqueleto: rótulo com largura fixa à esquerda,
     * valor que cresce e ocupa o meio, ações alinhadas à direita. É o que faz
     * conta, senha e site ficarem alinhados na vertical.
     */
    private Region detailRow(String label, String value, Node... trailing) {
        Label v = null;
        if (value != null) {
            v = new Label(value);
            v.getStyleClass().add("detail-value");
        }
        return detailRowNode(label, v, trailing);
    }

    /** Igual a {@link #detailRow}, mas o valor já vem pronto como nó (ex.: a senha). */
    private Region detailRowNode(String label, Node value, Node... trailing) {
        Label l = new Label(label);
        l.getStyleClass().add("detail-field-label");
        l.setMinWidth(80);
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

    private Button iconButton(String glyph, Runnable action) {
        Button b = new Button(glyph);
        b.getStyleClass().add("icon-button");
        b.setOnAction(e -> action.run());
        return b;
    }

    private Button outlineButton(String label, Runnable action) {
        Button b = new Button(label);
        b.getStyleClass().add("button-outline");
        b.setOnAction(e -> action.run());
        return b;
    }

    private void openExternal(String url) {
        String u = url.strip();
        if (!u.matches("(?i)^https?://.*")) {
            u = "https://" + u;
        }
        try {
            if (java.awt.Desktop.isDesktopSupported()
                    && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE)) {
                java.awt.Desktop.getDesktop().browse(java.net.URI.create(u));
            }
        } catch (Exception e) {
            AppLog.plain("falha ao abrir a URL no navegador", e);
        }
    }

    private static String monogram(String s) {
        String t = s == null ? "" : s.strip();
        return t.isEmpty() ? "?" : t.substring(0, 1).toUpperCase(Locale.ROOT);
    }

    private static String monogramColor(String s) {
        String[] palette = {"#2f6fd0", "#8a4fd8", "#2a9d8f", "#c47f2f", "#c0508a", "#4f7ad8", "#3aa76d"};
        int h = s == null ? 0 : s.toLowerCase(Locale.ROOT).hashCode();
        return palette[Math.floorMod(h, palette.length)];
    }

    /**
     * Avatar de uma credencial: o ícone real da marca (embutido — ver
     * BrandIcons, sem chamada de rede) quando reconhecemos o serviço; senão o
     * monograma colorido de sempre. Os dois usam a MESMA classe CSS de
     * tamanho/formato (ex.: "monogram"), só o conteúdo muda — por fora
     * continuam parecendo o mesmo "selo".
     */
    private Region avatarNode(PasswordEntry e, String sizeStyleClass, double tileSize) {
        Optional<BrandIcons.BrandIcon> found = BrandIcons.lookup(e.getService(), e.getUrl());
        if (found.isPresent()) {
            BrandIcons.BrandIcon icon = found.get();
            SVGPath path = new SVGPath();
            path.setContent(icon.pathData());
            path.setFill(Color.web(glyphColorFor(icon.hex())));
            // O caminho vem num viewBox de 24x24; a escala é o que o traz pro
            // tamanho do selo (com uma margem, pra não encostar nas bordas).
            double scale = (tileSize * 0.56) / 24.0;
            path.setScaleX(scale);
            path.setScaleY(scale);
            StackPane tile = new StackPane(path);
            tile.getStyleClass().add(sizeStyleClass);
            tile.setStyle("-fx-background-color: #" + icon.hex() + ";");
            return tile;
        }
        Label mono = new Label(monogram(e.getService()));
        mono.getStyleClass().add(sizeStyleClass);
        mono.setStyle("-fx-background-color: " + monogramColor(e.getService()) + ";");
        return mono;
    }

    /**
     * Branco ou quase-preto — o que der mais contraste sobre o fundo colorido
     * informado (hex de 6 dígitos, sem "#"). Necessário porque a cor oficial
     * de algumas marcas é bem clara (ex.: a Sony usa branco): sem isso, o
     * ícone (também branco) desapareceria em cima do próprio selo.
     */
    private static String glyphColorFor(String hex) {
        int r = Integer.parseInt(hex.substring(0, 2), 16);
        int g = Integer.parseInt(hex.substring(2, 4), 16);
        int b = Integer.parseInt(hex.substring(4, 6), 16);
        double brightness = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
        return brightness > 0.6 ? "#1a1f2b" : "#ffffff";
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
                || !isBlank(notesField.getText());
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
        a.setContentText(tr("form.switch.body"));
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

        Label heading = new Label(editing ? tr("form.edit.title") : tr("form.new.title"));
        heading.getStyleClass().add("detail-title");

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
        grid.add(fieldBlock(tr("service"), serviceField), 0, r);
        grid.add(fieldBlock(tr("account"), accountField), 1, r++);
        grid.add(fieldBlock(tr("password"), passwordRowNode()), 0, r++, 2, 1);
        grid.add(strengthRowNode(), 0, r++, 2, 1);
        grid.add(generationControlsNode(), 0, r++, 2, 1);
        grid.add(fieldBlock(tr("url"), urlField), 0, r++, 2, 1);
        grid.add(fieldBlock(tr("notes"), notesField), 0, r++, 2, 1);

        Button save = new Button(tr("form.save"));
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

        VBox body = new VBox(8, heading, grid, buttons);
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
     * Página "Segurança": a verificação de vazamentos inteira acontece aqui
     * mesmo — explicação, modo (nunca/manual/semanal/mensal), última
     * verificação, botão "verificar agora" e o resultado. Sem diálogo.
     */
    private Region buildSecurityPage() {
        VBox box = pageBody();

        // --- Bloco 1: como funciona ---
        Label explanation = new Label(tr("leakcheck.explanation"));
        explanation.setWrapText(true);

        // --- Bloco 2: frequência ---
        ToggleGroup group = new ToggleGroup();
        RadioButton never = leakModeRadio(group, "never", tr("leakcheck.mode.never"));
        RadioButton manual = leakModeRadio(group, "manual", tr("leakcheck.mode.manual"));
        RadioButton weekly = leakModeRadio(group, "weekly", tr("leakcheck.mode.weekly"));
        RadioButton monthly = leakModeRadio(group, "monthly", tr("leakcheck.mode.monthly"));
        switch (UserPreferences.loadLeakCheckMode()) {
            case "manual" -> manual.setSelected(true);
            case "weekly" -> weekly.setSelected(true);
            case "monthly" -> monthly.setSelected(true);
            default -> never.setSelected(true);
        }

        Label modesNote = new Label(tr("leakcheck.modes.note"));
        modesNote.setWrapText(true);
        modesNote.getStyleClass().add("field-help");

        Label prefSaved = new Label(tr("leakcheck.pref.saved"));
        prefSaved.getStyleClass().add("status-success");
        prefSaved.setVisible(false);
        prefSaved.setManaged(false);
        PauseTransition prefSavedHide = new PauseTransition(Duration.seconds(3));
        prefSavedHide.setOnFinished(e -> {
            prefSaved.setVisible(false);
            prefSaved.setManaged(false);
        });

        // --- Bloco 3: último resultado ---
        Label lastCheck = new Label(lastLeakCheckText());
        lastCheck.getStyleClass().add("field-help");

        Button checkAll = new Button(tr("leakcheck.checknow"));
        checkAll.getStyleClass().add("button-primary");
        checkAll.setOnAction(e -> runLeakCheck(List.copyOf(entries)));

        Runnable sync = () -> {
            javafx.scene.control.Toggle sel = group.getSelectedToggle();
            checkAll.setDisable(sel == null || "never".equals(sel.getUserData()));
        };
        sync.run();
        group.selectedToggleProperty().addListener((o, a, sel) -> {
            if (sel != null) {
                UserPreferences.saveLeakCheckMode((String) sel.getUserData());
                prefSaved.setVisible(true);
                prefSaved.setManaged(true);
                prefSavedHide.playFromStart();
            }
            sync.run();
        });

        boolean haveResult = !lastLeakResult.isEmpty();
        securityResult = new Label(haveResult ? lastLeakResult : tr("leakcheck.result.none"));
        securityResult.setWrapText(true);
        securityResult.getStyleClass().add(
                haveResult && lastLeakResultPwned ? "security-result-pwned" : "security-result");

        VBox frequency = new VBox(6, never, manual, weekly, monthly, modesNote, prefSaved);
        VBox result = new VBox(8, lastCheck, securityResult, new HBox(10, checkAll));

        box.getChildren().addAll(
                fieldBlock(tr("leakcheck.section.how"), explanation),
                fieldBlock(tr("leakcheck.section.frequency"), frequency),
                fieldBlock(tr("leakcheck.section.result"), result),
                fieldBlock(tr("security.recovery.title"), buildRecoverySection()));
        return box;
    }

    /**
     * Bloco "Frase de recuperação" da página Segurança: estado atual (tem ou
     * não) + botão de gerar/gerar de novo + botão de remover (só aparece se
     * já existir uma).
     */
    private Region buildRecoverySection() {
        Label explanation = new Label(tr("security.recovery.explanation"));
        explanation.setWrapText(true);

        boolean hasPhrase = storage != null && storage.hasRecoveryPhrase();
        Label status = new Label(hasPhrase ? tr("security.recovery.status.on") : tr("security.recovery.status.off"));
        status.getStyleClass().add(hasPhrase ? "status-success" : "status-neutral");

        Button generateBtn = new Button(hasPhrase ? tr("security.recovery.regenerate") : tr("security.recovery.generate"));
        generateBtn.getStyleClass().add("button-primary");
        generateBtn.setOnAction(e -> onGenerateRecoveryPhrase(hasPhrase));

        HBox buttons = new HBox(10, generateBtn);
        if (hasPhrase) {
            Button removeBtn = new Button(tr("security.recovery.remove"));
            removeBtn.getStyleClass().add("button-ghost");
            removeBtn.setOnAction(e -> onRemoveRecoveryPhrase());
            buttons.getChildren().add(removeBtn);
        }

        return new VBox(8, explanation, status, buttons);
    }

    /** Gera (ou REgera, substituindo a anterior) a frase de recuperação do cofre atual. */
    private void onGenerateRecoveryPhrase(boolean regenerating) {
        if (storage == null) {
            return;
        }
        if (regenerating && !confirmRegenerateRecoveryPhrase()) {
            return;
        }
        List<String> phrase = storage.generateRecoveryPhrase();
        showRecoveryPhraseScreen(phrase);
        showNav("security"); // reconstroi a página pra refletir o novo estado
    }

    private boolean confirmRegenerateRecoveryPhrase() {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        alert.setTitle(tr("security.recovery.regenerate.confirm.title"));
        alert.setHeaderText(tr("security.recovery.regenerate.confirm.title"));
        setWrappingContent(alert, tr("security.recovery.regenerate.confirm.body"));
        ButtonType yes = new ButtonType(tr("security.recovery.regenerate"), ButtonBar.ButtonData.OK_DONE);
        ButtonType no = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(yes, no);
        return alert.showAndWait().orElse(no) == yes;
    }

    /** Desativa a frase de recuperação do cofre atual, com confirmação antes. */
    private void onRemoveRecoveryPhrase() {
        if (storage == null || !storage.hasRecoveryPhrase()) {
            return;
        }
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        alert.setTitle(tr("security.recovery.remove.confirm.title"));
        alert.setHeaderText(tr("security.recovery.remove.confirm.title"));
        setWrappingContent(alert, tr("security.recovery.remove.confirm.body"));
        ButtonType yes = new ButtonType(tr("security.recovery.remove"), ButtonBar.ButtonData.OK_DONE);
        ButtonType no = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(yes, no);
        if (alert.showAndWait().orElse(no) == yes) {
            storage.removeRecoveryPhrase();
            showNav("security");
        }
    }

    private Region buildBackupPage() {
        VBox box = pageBody();
        box.getChildren().addAll(
                pageAction(tr("backup"), tr("backup.page.desc"), tr("backup.action"), this::onBackup),
                pageAction(tr("restore"), tr("restore.chooser.title"), tr("restore.action"), this::onRestoreBackup),
                pageAction(tr("menu.import"), tr("import.header"), tr("import.action"), this::onImport));
        return box;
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
                fieldBlock(tr("settings.list"), new VBox(6, showAccount, showAccountHelp)));
        return box;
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

    private Region pageAction(String title, String description, String actionLabel, Runnable action) {
        Label t = new Label(title);
        t.getStyleClass().add("field-label");
        Button go = new Button(actionLabel);
        go.getStyleClass().add("button-outline");
        go.setOnAction(e -> action.run());
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        HBox head = new HBox(10, t, sp, go);
        head.setAlignment(Pos.CENTER_LEFT);
        VBox card = new VBox(4, head);
        if (description != null && !description.isBlank()) {
            Label d = new Label(description);
            d.setWrapText(true);
            d.getStyleClass().add("cell-account");
            card.getChildren().add(d);
        }
        card.getStyleClass().add("detail-card");
        return card;
    }

    /**
     * "Bloquear cofre": limpa a chave e as credenciais da memória e volta para
     * a tela de desbloqueio. Se o usuário cancelar o desbloqueio, o app fecha.
     */
    private void lockVault() {
        if (idleTick != null) {
            idleTick.stop();
        }
        storage = null;
        entries.clear();
        revealedEntries.clear();
        leakCounts.clear();
        editingEntry = null;
        formOpen = false;
        if (unlockExistingVault() && storage != null) {
            entries.setAll(storage.loadAll());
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


    private RadioButton leakModeRadio(ToggleGroup group, String mode, String label) {
        RadioButton radio = new RadioButton(label);
        radio.setToggleGroup(group);
        radio.setUserData(mode);
        return radio;
    }

    /** "Última verificação: <data/hora>" no idioma atual, ou "nunca". */
    private String lastLeakCheckText() {
        long ts = UserPreferences.loadLastLeakCheckAt();
        if (ts == 0) {
            return tr("leakcheck.lastcheck.never");
        }
        String formatted = java.time.LocalDateTime
                .ofInstant(java.time.Instant.ofEpochMilli(ts), java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter
                        .ofLocalizedDateTime(java.time.format.FormatStyle.SHORT)
                        .withLocale(language));
        return tr("leakcheck.lastcheck", formatted);
    }

    /**
     * Roda a verificação de vazamentos para as credenciais dadas, numa thread
     * separada — a consulta é uma ou mais chamadas de rede e não pode travar a
     * interface. Deduplica por senha: cada senha distinta é consultada uma vez.
     * O resultado vai só para a barra de status (nada de popup), e o instante
     * é gravado apenas se a varredura terminar sem erro de rede.
     */
    private void runLeakCheck(List<PasswordEntry> toCheck) {
        if (toCheck.isEmpty()) {
            setStatus(tr("leakcheck.empty"), false);
            return;
        }
        boolean single = toCheck.size() == 1;
        String singleService = single ? toCheck.get(0).getService() : null;
        setStatus(tr("leakcheck.running"), false);

        Thread worker = new Thread(() -> {
            // senha distinta -> credenciais que a usam
            Map<String, List<PasswordEntry>> byPassword = toCheck.stream()
                    .collect(Collectors.groupingBy(PasswordEntry::getPassword));

            List<String> pwnedServices = new ArrayList<>();
            Map<PasswordEntry, Long> results = new IdentityHashMap<>();
            long lastPrevalence = 0;
            try {
                for (Map.Entry<String, List<PasswordEntry>> pwGroup : byPassword.entrySet()) {
                    long count = pwnedPasswordsClient.prevalence(pwGroup.getKey());
                    for (PasswordEntry e : pwGroup.getValue()) {
                        results.put(e, count);
                    }
                    if (count > 0) {
                        pwGroup.getValue().forEach(e -> pwnedServices.add(e.getService()));
                        lastPrevalence = count;
                    }
                }
            } catch (IOException ex) {
                // Sem internet, API fora do ar, timeout: informa e sai sem
                // gravar o instante — a próxima abertura tenta de novo.
                // Tratado como "vault": a exceção pode vir da desserialização
                // da resposta da HIBP, cujo corpo está ligado a hash de senha,
                // então só o TIPO da exceção e as frames nossas vão para o log.
                AppLog.vault("verificação de vazamentos falhou", ex);
                Platform.runLater(() -> setStatus(tr("leakcheck.offline"), false));
                return;
            }

            UserPreferences.saveLastLeakCheckAt(System.currentTimeMillis());

            List<String> pwned = pwnedServices.stream().distinct().toList();
            long prevalence = lastPrevalence;
            int checkedCount = toCheck.size();
            Platform.runLater(() -> {
                leakCounts.putAll(results);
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
                lastLeakResult = msg;
                lastLeakResultPwned = pwnedFound;
                if (securityResult != null) {
                    securityResult.setText(msg);
                    securityResult.getStyleClass().setAll(pwnedFound ? "security-result-pwned" : "security-result");
                    securityResult.setVisible(true);
                    securityResult.setManaged(true);
                }
            });
        }, "leak-check");
        worker.setDaemon(true);
        worker.start();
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
        return MessageFormat.format(messages.getString(key), args);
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
            if (!is) {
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

    /** Opções de geração sempre visíveis (tipos de caractere + tamanho). */
    private Region generationControlsNode() {
        HBox lengthBox = new HBox(8, new Label(tr("length")), lengthSpinner);
        lengthBox.setAlignment(Pos.CENTER_LEFT);
        // FlowPane: tudo numa linha quando cabe, e quebra pra segunda linha só
        // se a janela ficar estreita — em vez de forçar largura mínima.
        FlowPane options = new FlowPane(16, 6, upperCheck, lowerCheck, numberCheck, symbolCheck, lengthBox);
        options.setAlignment(Pos.CENTER_LEFT);
        return fieldBlock(tr("options.generation"), options);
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
        strengthLabel.setText(result.label());
        strengthLabel.setStyle("-fx-text-fill: " + result.color() + ";");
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
            String password = generator.generate(
                    normalizedPasswordLength(),
                    upperCheck.isSelected(),
                    lowerCheck.isSelected(),
                    numberCheck.isSelected(),
                    symbolCheck.isSelected());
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
        PasswordEntry newEntry = new PasswordEntry(
                service.trim(), account.trim(), finalPassword,
                url, notes,
                upperCheck.isSelected(), lowerCheck.isSelected(),
                numberCheck.isSelected(), symbolCheck.isSelected(),
                normalizedPasswordLength());

        boolean isNewCredential = editingEntry == null;
        if (editingEntry != null) {
            // Estamos editando: remove o objeto antigo específico da lista.
            entries.remove(editingEntry);
            revealedEntries.remove(editingEntry);
        } else {
            // Não estamos editando: se já existir uma credencial pra esse
            // mesmo serviço+conta, ela é substituída (evita duplicar linhas).
            entries.removeIf(existing -> existing.getService().equalsIgnoreCase(service.trim())
                    && existing.getAccount().equalsIgnoreCase(account.trim()));
        }
        entries.add(newEntry);
        storage.saveAll(entries); // reescreve o arquivo .txt inteiro com a lista atualizada

        // Só credenciais NOVAS entram na contagem dos 30 dias do lembrete de
        // backup (ver checkBackupReminder) — editar uma senha já existente
        // não conta como "algo novo para proteger" para efeito deste aviso.
        if (isNewCredential) {
            UserPreferences.markBackupPendingIfNeeded();
        }

        setStatus(tr("status.saved", service.trim()), true);
        editingEntry = null;
        formOpen = false;
        clearFormFields();
        if (credentialList != null) {
            pageSubtitle.setText(vaultCountText(entries.size()));
            credentialList.getSelectionModel().select(newEntry);
            renderDetail(newEntry);
            refreshVaultLayout();
        }

        // Aviso de senha duplicada: comparado DEPOIS de já ter salvo, porque
        // "sem bloquear nem nada" — a credencial já está garantida no cofre
        // antes de qualquer aviso aparecer na tela.
        List<String> outrosServicos = entries.stream()
                .filter(existing -> existing != newEntry && existing.getPassword().equals(newEntry.getPassword()))
                .map(PasswordEntry::getService)
                .distinct()
                .toList();
        if (!outrosServicos.isEmpty()) {
            showDuplicatePasswordWarning(newEntry.getService(), String.join(", ", outrosServicos));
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

        try {
            storage.exportEncryptedCopy(destino.toPath());
            // Zera o lembrete dos 30 dias (ver checkBackupReminder): a partir
            // de agora, o conteúdo do cofre existe fora desta máquina.
            UserPreferences.saveLastBackupAt(System.currentTimeMillis());
            setStatus(tr("status.backup.success", destino.getName()), true);
        } catch (IOException e) {
            // Pendrive removido no meio, pasta sem permissão de escrita, disco
            // cheio... nada disso pode derrubar o app.
            AppLog.plain("falha ao exportar o backup do cofre", e);
            showError(tr("error.backup.failed", e.getMessage()));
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

        if (askRestorePassword(arquivo)) {
            // O storage e a lista de credenciais já foram trocados dentro do
            // diálogo (ver askRestorePassword) — aqui só falta atualizar a
            // tela com o resultado.
            if ("vault".equals(currentNav)) {
                showNav("vault");
            }
            setStatus(tr("status.restore.success", arquivo.getName()), true);
        }
    }

    /**
     * Janela "digite a senha mestre do backup". Se a senha abrir o arquivo,
     * já EXECUTA a restauração ali dentro (troca storage, recarrega entries,
     * zera o lembrete de backup) e devolve true.
     *
     * Pede confirmação por dentro do próprio cabeçalho do diálogo (menciona
     * o nome do arquivo e o que vai acontecer), em vez de um segundo popup de
     * "tem certeza?" separado — menos cliques, mesma clareza.
     */
    private boolean askRestorePassword(File backupFile) {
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
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            char[] typed = field.getText().toCharArray();
            try {
                PasswordStorage restaurado = PasswordStorage.restoreFromBackup(backupFile.toPath(), typed);

                storage = restaurado;
                entries.setAll(restaurado.loadAll());
                // As credenciais antigas (reveladas nesta sessão) não existem
                // mais como objetos na lista nova — IdentityHashMap nunca ia
                // "confundir" um objeto diferente com outro, mas não faz
                // sentido guardar referências a algo que já foi substituído.
                revealedEntries.clear();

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
            } finally {
                java.util.Arrays.fill(typed, '\0');
            }
        });

        Optional<ButtonType> result = dialog.showAndWait();
        return result.isPresent() && result.get() == okType;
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
        VaultImporter.Result built = VaultImporter.build(dataRows, mapping, accFallback, headers);

        String mode = (String) dedupe.getSelectedToggle().getUserData();
        Set<String> keys = new HashSet<>();
        for (PasswordEntry e : entries) {
            keys.add(dedupeKey(e));
        }
        int added = 0;
        int skippedDup = 0;
        for (PasswordEntry e : built.entries()) {
            String k = dedupeKey(e);
            boolean dup = keys.contains(k);
            if (dup && "skip".equals(mode)) {
                skippedDup++;
                continue;
            }
            if (dup && "replace".equals(mode)) {
                entries.removeIf(x -> dedupeKey(x).equals(k));
                revealedEntries.removeIf(x -> dedupeKey(x).equals(k));
            }
            entries.add(e);
            keys.add(k);
            added++;
        }
        if (added > 0) {
            storage.saveAll(entries);
        }
        AppLog.plain("importadas " + added + " credenciais de arquivo CSV");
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
        return (e.getService() + " " + e.getAccount()).toLowerCase(Locale.ROOT).strip();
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
            long size = Files.size(file);
            byte[] buf = new byte[8192];
            java.security.SecureRandom rnd = new java.security.SecureRandom();
            try (java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(
                    file, java.nio.file.StandardOpenOption.WRITE)) {
                long done = 0;
                while (done < size) {
                    rnd.nextBytes(buf);
                    int n = (int) Math.min(buf.length, size - done);
                    ch.write(java.nio.ByteBuffer.wrap(buf, 0, n));
                    done += n;
                }
                ch.force(true);
            }
            Files.delete(file);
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
        entries.remove(selected);
        revealedEntries.remove(selected);
        storage.saveAll(entries);
        setStatus(tr("status.removed"), true);
        formOpen = false;
        editingEntry = null;
        if (credentialList != null) {
            pageSubtitle.setText(vaultCountText(entries.size()));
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
        // Cópia de SENHA: mensagem de senha copiada e limpeza automática em 5 min.
        copyToClipboard(value, tr("status.copied"), true);
    }

    /**
     * Versão parametrizada de copyToClipboard: a mesma escrita adiada + segunda
     * tentativa, mas deixando quem chama escolher a mensagem de sucesso e se a
     * área de transferência deve ser limpa depois.
     *
     * O login (e-mail/usuário) usa autoClear=false: é um identificador, não um
     * segredo, então apagá-lo do Ctrl+V depois de 5 minutos só surpreenderia
     * o usuário. Só a senha passa pelo scheduleClipboardClear.
     */
    private void copyToClipboard(String value, String successMessage, boolean autoClear) {
        Platform.runLater(() -> {
            if (writeToClipboard(value)) {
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
                if (writeToClipboard(value)) {
                    setStatus(successMessage, true);
                    if (autoClear) {
                        scheduleClipboardClear(value);
                    }
                } else {
                    setStatus(tr("status.copy.failed"), false);
                }
            });
        });
    }

    /**
     * Agenda a limpeza da área de transferência 5 minutos depois de uma
     * cópia bem-sucedida — proteção contra alguém colar a senha muito tempo
     * depois, num programa qualquer, sem querer (ou sem lembrar que ela ainda
     * estava lá).
     *
     * Cancela qualquer temporizador anterior antes de criar um novo: copiar
     * uma segunda senha reinicia a contagem para ELA, em vez de acumular
     * vários temporizadores tentando limpar valores diferentes.
     *
     * Ao final dos 5 minutos, só limpa se a área de transferência AINDA tiver
     * exatamente esse valor — se o usuário já copiou outra coisa nesse meio
     * tempo (mesmo algo de fora do app), essa cópia alheia não é apagada.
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
        clipboardClearTimer = new PauseTransition(Duration.minutes(5));
        clipboardClearTimer.setOnFinished(e -> {
            Clipboard clipboard = Clipboard.getSystemClipboard();
            if (value.equals(clipboard.getString())) {
                clipboard.clear();
            }
        });
        clipboardClearTimer.play();
    }

    /** Faz a escrita em si e devolve true só se a área de transferência realmente ficou com o texto. */
    private boolean writeToClipboard(String value) {
        Clipboard clipboard = Clipboard.getSystemClipboard();
        ClipboardContent content = new ClipboardContent();
        content.putString(value);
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
            storage = PasswordStorage.createNew(password.toCharArray());
            masterPasswordService.deleteKeyFile();
            return offerRecoveryPhraseOnCreation();
        }

        // Caminho 3: primeira execução nesta máquina.
        String newPassword = askNewMasterPassword();
        if (newPassword == null) {
            return false;
        }
        storage = PasswordStorage.createNew(newPassword.toCharArray());
        return offerRecoveryPhraseOnCreation();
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
     * Devolve true se a pessoa concluiu (apertou "Continuar"); false se
     * fechou a janela (X) sem concluir.
     */
    private boolean showRecoveryPhraseScreen(List<String> words) {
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
    private boolean confirmScheduleReset() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(tr("reset.confirm.title"));
        dialog.setHeaderText(tr("reset.confirm.header"));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);

        String phrase = tr("reset.confirm.phrase");
        Label prompt = new Label(tr("reset.confirm.prompt", phrase));
        prompt.setWrapText(true);
        prompt.setMaxWidth(360);
        TextField confirmField = new TextField();
        confirmField.setPromptText(phrase);
        Label error = new Label();
        error.getStyleClass().add("error-label");
        dialog.getDialogPane().setContent(new VBox(10, prompt, confirmField, error));

        ButtonType okType = new ButtonType(tr("reset.confirm.button"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);

        Node okButton = dialog.getDialogPane().lookupButton(okType);
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            if (!confirmField.getText().trim().equalsIgnoreCase(phrase)) {
                error.setText(tr("reset.confirm.mismatch", phrase));
                event.consume();
            }
        });

        Optional<ButtonType> result = dialog.showAndWait();
        return result.isPresent() && result.get() == okType;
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
        dialog.setHeaderText(tr("unlock.header"));
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);

        PasswordField field = new PasswordField();
        field.setPromptText(tr("prompt.master"));
        Label error = new Label();
        error.getStyleClass().add("error-label");

        // Saída para quem PERDEU a senha mestre: sem isto, ficaria trancado
        // para fora do app para sempre. Agenda um reset com carência (ver
        // VaultReset e confirmScheduleReset).
        Hyperlink forgot = new Hyperlink(tr("reset.link"));
        forgot.getStyleClass().add("reset-link");
        forgot.setOnAction(e -> {
            if (confirmScheduleReset()) {
                Instant when = VaultReset.schedule();
                showResetScheduled(when);
                dialog.close(); // não dá para abrir o cofre agora; encerra
            }
        });

        // Segunda saída, bem menos drástica: quem CONFIGUROU uma frase de
        // recuperação não precisa apagar o cofre pra recuperar o acesso.
        Hyperlink recover = new Hyperlink(tr("recovery.unlock.link"));
        recover.getStyleClass().add("reset-link");
        recover.setOnAction(e -> {
            if (onRecoverWithPhrase()) {
                dialog.close(); // já destravado pela recuperação
            }
        });

        VBox content = new VBox(10, field, error, new HBox(16, forgot, recover));
        dialog.getDialogPane().setContent(content);

        ButtonType okType = new ButtonType(tr("button.open"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(tr("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(okType, cancelType);
        Node okButton = dialog.getDialogPane().lookupButton(okType);
        // Enter na senha dispara "Abrir" (Button.fire() respeita o estado
        // desabilitado, então não faz nada enquanto a janela está travada).
        field.setOnAction(e -> ((Button) okButton).fire());

        // Relógio de 1 em 1 segundo, usado só enquanto a janela está travada:
        // é ele que faz a contagem regressiva andar na tela e devolve o botão
        // quando o tempo acaba. Criado vazio primeiro porque o Runnable abaixo
        // precisa referenciá-lo (e ele, o Runnable).
        Timeline countdown = new Timeline();
        countdown.setCycleCount(Animation.INDEFINITE);

        Runnable atualizarEstado = () -> {
            long faltando = throttle.remainingBlockSeconds();
            boolean travado = faltando > 0;
            okButton.setDisable(travado);
            field.setDisable(travado);
            if (travado) {
                error.setText(tr("error.locked", UnlockThrottle.formatSeconds(faltando)));
            } else {
                countdown.stop();
                // Só mostra o aviso se já houve erro nesta contagem; numa
                // abertura limpa a janela aparece sem mensagem nenhuma.
                if (throttle.remainingAttempts() < UnlockThrottle.MAX_ATTEMPTS) {
                    error.setText(tr("error.master.wrong.attempts", throttle.remainingAttempts()));
                }
                field.requestFocus();
            }
        };
        countdown.getKeyFrames().add(new KeyFrame(Duration.seconds(1), e -> atualizarEstado.run()));

        // O app pode estar sendo aberto JÁ dentro de um bloqueio começado numa
        // execução anterior — por isso o estado é conferido antes de mostrar.
        atualizarEstado.run();
        if (throttle.isBlocked()) {
            countdown.play();
        }

        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            if (throttle.isBlocked()) {
                event.consume();
                return;
            }
            char[] typed = field.getText().toCharArray();
            try {
                storage = PasswordStorage.unlock(typed);
                throttle.registerSuccess(); // acertou: zera o histórico de erros
            } catch (VaultCrypto.WrongPasswordException e) {
                if (throttle.registerFailure() > 0) {
                    countdown.playFromStart();
                }
                field.clear();
                atualizarEstado.run();
                event.consume(); // cancela o clique: a janela continua aberta
            } finally {
                java.util.Arrays.fill(typed, '\0');
            }
        });

        Optional<ButtonType> result = dialog.showAndWait();
        countdown.stop(); // nunca deixa o relógio rodando depois da janela fechar
        // storage != null sozinho já basta: tanto o botão "Abrir" (senha
        // certa) quanto o link de recuperação (que fecha a janela sem
        // clicar em nenhum ButtonType) deixam storage pronto quando dão certo.
        return storage != null;
    }

    /**
     * Janela da primeira execução: pede para o usuário criar uma senha mestre
     * (digitada duas vezes, para evitar erro de digitação). Devolve a senha
     * escolhida, ou null se o usuário fechar a janela sem cadastrar.
     */
    private String askNewMasterPassword() {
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
        VBox content = new VBox(10, pass1, pass2, error);
        dialog.getDialogPane().setContent(content);

        ButtonType okType = new ButtonType(tr("button.register"), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().add(okType);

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
            if (p1 == null || p1.isBlank()) {
                error.setText(tr("error.master.empty"));
                event.consume();
            } else if (!p1.equals(p2)) {
                error.setText(tr("error.master.mismatch"));
                event.consume();
            }
        });

        // resultConverter decide o que o showAndWait() vai devolver quando a
        // janela fechar, dependendo de qual botão foi clicado.
        dialog.setResultConverter(bt -> bt == okType ? pass1.getText() : null);
        Optional<String> result = dialog.showAndWait(); // bloqueia até o usuário fechar a janela
        return result.orElse(null);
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
