package com.revolkov.vault;

import javafx.animation.Animation;
import javafx.animation.PauseTransition;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.Clipboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;
import com.revolkov.vault.bridge.BridgeConfig;
import com.revolkov.vault.bridge.BridgeServer;
import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.service.AccountMask;
import com.revolkov.vault.service.AppLog;
import com.revolkov.vault.service.AutoBackup;
import com.revolkov.vault.service.BackupFailure;
import com.revolkov.vault.service.BackupPolicy;
import com.revolkov.vault.ui.AppIcons;
import com.revolkov.vault.service.ClipboardGuard;
import com.revolkov.vault.service.LeakCheckSession;
import com.revolkov.vault.service.LeakCheckSummary;
import com.revolkov.vault.service.PasswordStorage;
import com.revolkov.vault.service.PasswordStrengthEvaluator;
import com.revolkov.vault.service.PwnedPasswordsClient;
import com.revolkov.vault.service.TrialGate;
import com.revolkov.vault.service.UnlockThrottle;
import com.revolkov.vault.service.UserPreferences;
import com.revolkov.vault.service.VaultCrypto;
import com.revolkov.vault.service.VaultLock;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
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
public class MainApp extends Application implements AppContext {

    // Texto usado no lugar da senha real quando ela está "escondida" na tabela.
    static final String MASKED_PASSWORD = "••••••••";
    // Diálogos simples (erro/aviso/informação) com o tema do app.
    private final Dialogs dialogs = new Dialogs(this);
    // Nome do app, centralizado aqui para não repetir a string em vários lugares.
    static final String APP_NAME = "REVOLKOV VAULT";

    // "Serviços" (classes que fazem o trabalho pesado). A tela só chama esses
    // objetos e mostra o resultado na interface — ela não sabe COMO cada coisa
    // é feita (gerar senha, salvar em arquivo, etc.), só QUEM faz.
    // Só existe depois que o usuário digita a senha mestre: sem a chave
    // derivada dela, não há como ler nem gravar o cofre criptografado.
    // volatile: a integração com o navegador (BridgeServer) lê "aberto ou
    // bloqueado" de outra thread.
    private volatile PasswordStorage storage;
    // Porta local da extensão do navegador; null = integração desligada.
    private BridgeServer bridgeServer;
    // Registro do revolkov-bridge.exe nos navegadores: off / dev / pending / registered / failed.
    private volatile String bridgeHostState = "off";
    // Extensões pareadas (aprovação com código, lista, remoção).
    private final BrowserPairings browserPairings = new BrowserPairings(this, this::dropBridgeConnections);
    // Busca e preenchimento pedidos pela extensão (dentro da sessão cifrada).
    private final BrowserFill browserFill = new BrowserFill(this);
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

    // Verificação de vazamentos nesta sessão (resultados, progresso,
    // cancelamento): dividida com a página Segurança e a faixa do detalhe.
    private final LeakCheckState leak = new LeakCheckState();
    // Página "Segurança": um objeto só, que lembra a aba aberta e atualiza o
    // card de resultado enquanto uma verificação roda.
    private final SecurityPage securityPage = new SecurityPage(this, leak);
    // Painel de detalhes (modo leitura): lembra histórico aberto, campos
    // revelados e o relógio do código 2FA da credencial mostrada.
    private final DetailPane detailPane = new DetailPane(this, leak);
    // Formulário de nova credencial / edição / nota (painel direito).
    private final CredentialForm form = new CredentialForm(this);
    // Janelas da senha mestre e o caminho até o cofre ficar aberto.
    private final MasterPasswordDialogs masterDialogs = new MasterPasswordDialogs(this);
    private final VaultOpening vaultOpening = new VaultOpening(this, masterDialogs);
    // Windows Hello (auxiliar revolkov-hello.exe); sem ele, o recurso não aparece.
    private final com.revolkov.vault.service.WindowsHelloBridge hello = new com.revolkov.vault.service.WindowsHelloBridge();

    // Auto-lock por inatividade (ver armIdleLock / autoLock).
    private javafx.animation.Timeline idleTick;
    private long idleDeadline;
    private int autoLockMinutes;
    // Preferência "mostrar a conta na lista" (ver Configurações e credentialCell).
    private boolean showAccountInList = UserPreferences.loadShowAccountInList();
    private boolean idleFiltersInstalled;
    private Label autoLockLabel;

    // FilteredList "envolve" a lista `entries` e deixa esconder itens que não
    // batem com o texto digitado na busca, sem apagar nada da lista original.
    private FilteredList<PasswordEntry> filteredEntries;

    // Filtro da lista em "Meu cofre": null = todas; FILTER_FAVORITES; ou o nome de uma etiqueta.
    private String vaultFilter;
    private ComboBox<String> filterCombo;
    private static final String FILTER_FAVORITES = "\u0000favorites";
    private static final String FILTER_NOTES = "\u0000notes";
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
    // true enquanto TROCAMOS a seleção da lista por código (reverter ou forçar
    // um item). Sem isso, o listener de seleção reentraria e chamaria de novo
    // o diálogo "salvar antes de trocar".
    private boolean switchGuardActive;
    // Layout responsivo do "Meu cofre": em janela estreita, lista e detalhes
    // se ALTERNAM (com um "voltar") em vez de dividir a largura.
    private HBox vaultView;
    private VBox vaultListCol;
    private boolean vaultCompact;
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

        // Integração com o navegador (se ligada): sobe logo depois da trava de
        // instância única, e responde "bloqueado" até o cofre abrir.
        if (UserPreferences.loadBrowserBridgeEnabled()) {
            startBrowserBridge();
        }

        // Antes de mostrar qualquer coisa, o cofre precisa ser criado (na
        // primeira execução) ou desbloqueado com a senha mestre. Se o usuário
        // fechar essa etapa, encerramos o app: sem a chave derivada da senha,
        // não há como descriptografar nada para exibir.
        if (!vaultOpening.setUpVault()) {
            Platform.exit();
            return;
        }

        // Descriptografa o cofre e carrega as credenciais para a lista em memória.
        entries.addAll(storage.loadAll());

        // BorderPane divide a janela em regiões: topo, centro, esquerda, direita, baixo.
        // Usamos só "topo" (cabeçalho + formulário) e "centro" (busca + tabela).
        primaryStage = stage;
        showInterface(1280, 720); // 720p por padrão
        if (UserPreferences.loadAutoTypeEnabled()) {
            autoType.startWatching();
        }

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
        stopBrowserBridge();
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
     * BackupPolicy; marcado em CredentialForm.save(), onDelete() e ImportDialog via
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
        Dialogs.setWrappingContent(alert, tr("backup.reminder.content"));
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
        showNotice(tr("status.duplicates.found", totalContas), "vault"::equals);
    }

    // Em que páginas a faixa de aviso aparece (o texto continua guardado nas outras).
    private java.util.function.Predicate<String> noticeWhere = id -> true;

    /** Mostra (ou troca o texto de) a faixa de aviso dispensável, em todas as páginas. */
    private void showNotice(String text) {
        showNotice(text, id -> true);
    }

    /**
     * Faixa só nas páginas em que o aviso faz sentido: "senhas repetidas" e
     * "a verificação falhou" são sobre o cofre — em Configurações, Ajuda ou
     * Lixeira eram ruído (e na Segurança a falha já aparece na própria página).
     */
    private void showNotice(String text, java.util.function.Predicate<String> where) {
        noticeWhere = where;
        noticeText = text;
        if (noticeBanner == null) {
            return;
        }
        ((Label) noticeBanner.getChildren().get(0)).setText(text == null ? "" : text);
        boolean on = text != null && (currentNav == null || noticeWhere.test(currentNav));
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
        Dialogs.setWrappingContent(alert, tr("duplicate.content"));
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
                localLabel(), sbSpacer, statusLabel, sbGap, autoLockLabel);
        statusBar.getStyleClass().add("status-bar");
        statusBar.setAlignment(Pos.CENTER_LEFT);

        pageTitle = new Label();
        pageTitle.getStyleClass().add("page-title");
        pageSubtitle = new Label();
        pageSubtitle.getStyleClass().add("page-subtitle");
        // Página sem subtítulo (Segurança, Configurações): a linha vazia não ocupa espaço.
        pageSubtitle.managedProperty().bind(pageSubtitle.textProperty().isNotEmpty());
        pageSubtitle.visibleProperty().bind(pageSubtitle.managedProperty());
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
        showNotice(noticeText, noticeWhere); // troca de idioma reconstrói o shell: mantém o aviso

        scene = new Scene(shell, width, height);
        applyTheme(scene);

        installAccelerators();

        primaryStage.setScene(scene);
        primaryStage.setTitle(trialStatus.limited() && trialStatus.expiresAt() != null
                ? APP_NAME + " — " + tr("trial.title.suffix",
                        TrialGate.formatExpiry(trialStatus.expiresAt(), language))
                : APP_NAME);
        primaryStage.setMinWidth(900);
        // 520 e não 600: num notebook 1366x768 com escala de 125%, a área útil
        // acima da barra de tarefas tem uns 574 de altura; com 600 a janela
        // não cabia inteira. O layout continua utilizável com 520 (as páginas rolam).
        primaryStage.setMinHeight(520);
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

    // Preenchimento em outros programas (atalho global): ver AutoType.
    private final AutoType autoType = new AutoType(new AutoType.Host() {
        @Override
        public boolean vaultOpen() {
            return storage != null;
        }

        @Override
        public List<PasswordEntry> entries() {
            return List.copyOf(entries);
        }

        @Override
        public boolean writeSecretToClipboard(String value) {
            return writeToClipboard(value, true);
        }

        @Override
        public void styleScene(Scene s) {
            applyTheme(s);
        }

        @Override
        public void showMainWindow() {
            if (primaryStage != null) {
                primaryStage.setIconified(false);
                primaryStage.show();
                primaryStage.toFront();
                primaryStage.requestFocus();
            }
        }

        @Override
        public String text(String key, Object... args) {
            return tr(key, args);
        }
    });

    @Override
    public void shortcutsChanged() {
        installAccelerators();
        if (UserPreferences.loadAutoTypeEnabled() && AutoType.gnomeAvailable()) {
            AutoType.registerGnome(Shortcuts.get(Shortcuts.Action.AUTOTYPE), tr("autotype.gnome.name"));
        }
    }

    @Override
    public boolean autoTypeEnabled() {
        return UserPreferences.loadAutoTypeEnabled();
    }

    @Override
    public boolean setAutoTypeEnabled(boolean enabled) {
        if (enabled) {
            if (AutoType.gnomeAvailable()
                    && !AutoType.registerGnome(Shortcuts.get(Shortcuts.Action.AUTOTYPE), tr("autotype.gnome.name"))) {
                return false;
            }
            UserPreferences.saveAutoTypeEnabled(true);
            autoType.startWatching();
        } else {
            if (AutoType.gnomeAvailable()) {
                AutoType.unregisterGnome();
            }
            UserPreferences.saveAutoTypeEnabled(false);
            autoType.stopWatching();
        }
        return true;
    }

    /** Atalhos da janela, do jeito que a pessoa escolheu (ver Shortcuts e a página Ajuda). */
    void installAccelerators() {
        if (scene == null) {
            return;
        }
        scene.getAccelerators().clear();
        scene.getAccelerators().put(Shortcuts.get(Shortcuts.Action.SEARCH),
                () -> { if (searchField != null) searchField.requestFocus(); });
        scene.getAccelerators().put(Shortcuts.get(Shortcuts.Action.HELP),
                () -> new HelpPage(this, APP_NAME).showShortcutsDialog());
        scene.getAccelerators().put(Shortcuts.get(Shortcuts.Action.LOCK), this::lockVaultManually);
        scene.getAccelerators().put(Shortcuts.get(Shortcuts.Action.NEW),
                () -> { if ("vault".equals(currentNav)) startNewCredential(); });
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

    /** "Cofre local" na barra de status, com o ícone desenhado do cofre. */
    private Label localLabel() {
        Label l = new Label(tr("statusbar.local"));
        l.setGraphic(AppIcons.icon(AppIcons.VAULT, 13));
        l.setGraphicTextGap(6);
        return l;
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
                navButton("vault", AppIcons.VAULT, tr("nav.vault")),
                navButton("security", AppIcons.SHIELD, tr("nav.security")),
                navButton("backup", AppIcons.ARCHIVE, tr("nav.backup")),
                navButton("phone", AppIcons.PHONE, tr("nav.phone")),
                navButton("trash", AppIcons.TRASH, tr("nav.trash")));

        Region spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);

        VBox bottomNav = new VBox(4,
                navButton("settings", AppIcons.GEAR, tr("nav.settings")),
                navButton("help", AppIcons.HELP, tr("nav.help")));

        Button lockBtn = new Button(tr("nav.lock"));
        lockBtn.setGraphic(AppIcons.icon(AppIcons.LOCK, 17, "app-icon-nav"));
        lockBtn.setGraphicTextGap(8);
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

    private Button navButton(String id, String iconPath, String label) {
        // Ícone desenhado (AppIcons), não emoji: no Windows os emoji saíam
        // pequenos, desalinhados e o leitor de tela lia o nome deles junto.
        Button b = new Button(label);
        b.setGraphic(AppIcons.icon(iconPath, 18, "app-icon-nav"));
        b.setGraphicTextGap(12);
        b.getStyleClass().add("nav-item");
        b.setMaxWidth(Double.MAX_VALUE);
        b.setAlignment(Pos.CENTER_LEFT);
        // Sair da página com um formulário alterado: mesma pergunta de trocar de
        // credencial ou fechar a janela (salvar / descartar / cancelar).
        b.setOnAction(e -> {
            if (confirmLeaveForm()) {
                showNav(id);
            }
        });
        navButtons.put(id, b);
        return b;
    }

    /** Troca a página do centro e atualiza barra de página + item ativo da nav. */
    private void showNav(String id) {
        currentNav = id;
        form.hide();
        clearStatus();
        showNotice(noticeText, noticeWhere); // a faixa só aparece nas páginas dela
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
            case "security" -> pageOf(tr("nav.security"), "", securityPage.build());
            case "backup" -> pageOf(tr("nav.backup"), tr("backup.page.subtitle"), new BackupPage(this).build());
            case "phone" -> pageOf(tr("nav.phone"), tr("phone.page.subtitle"), new PhonePage(this).build());
            case "trash" -> pageOf(tr("nav.trash"), tr("trash.page.subtitle"), new TrashPage(this).build());
            case "settings" -> pageOf(tr("nav.settings"), "", new SettingsPage(this).build());
            case "help" -> pageOf(tr("nav.help"), "", new HelpPage(this, APP_NAME).build());
            default -> { }
        }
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
    @Override
    public void toggleFavorite(PasswordEntry e) {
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
        credentialList.setAccessibleText(tr("vault.list.name"));
        credentialList.setCellFactory(lv -> credentialCell());
        Label ph = new Label(tr("empty.hint"));
        ph.getStyleClass().add("empty-hint");
        ph.setWrapText(true);
        credentialList.setPlaceholder(ph);
        credentialList.getSelectionModel().selectedItemProperty().addListener((o, old, sel) -> {
            if (switchGuardActive) {
                return;
            }
            detailPane.selectionChanged(sel); // histórico fechado, campos mascarados
            // Clicar em outra credencial com um formulário aberto: se nada mudou,
            // troca direto; se mudou, pergunta salvar / descartar / cancelar.
            if (form.isOpen() && sel != null) {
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
            if (!form.isOpen()) {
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

        vaultListCol = new VBox(10, new HBox(8, searchField, sortCombo,
                Widgets.screenReaderLabel(tr("vault.search"), searchField),
                Widgets.screenReaderLabel(tr("sort.label"), sortCombo)),
                filterCombo, Widgets.screenReaderLabel(tr("filter.label"), filterCombo), credentialList);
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
                // O detalhe ganha (ou perde) a barra "← Voltar": sem refazê-lo,
                // estreitar a janela com uma credencial aberta deixava a tela
                // só no detalhe, sem caminho de volta para a lista.
                renderDetail(selectedEntry());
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
        boolean showDetail = form.isOpen() || selectedEntry() != null;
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

    /**
     * Botão direito numa credencial da lista: as ações mais usadas sem abrir
     * a credencial. O clique direito NÃO seleciona (em janela estreita,
     * selecionar troca a lista pelo detalhe e o menu sumia junto); cada ação
     * age direto na credencial clicada. Só "Editar" e "Duplicar" abrem ela.
     */
    private ContextMenu credentialMenu(PasswordEntry e) {
        ContextMenu menu = new ContextMenu();
        java.util.function.BiFunction<String, Runnable, MenuItem> item = (text, action) -> {
            MenuItem mi = new MenuItem(text);
            mi.setOnAction(a -> {
                if (entries.contains(e)) { // ainda está no cofre (o menu pode ter ficado aberto)
                    action.run();
                }
            });
            return mi;
        };
        Runnable select = () -> credentialList.getSelectionModel().select(e);
        if (e.isNote()) {
            MenuItem copyNote = item.apply(tr("note.copy"), () -> copyText(e.getNotes(), tr("note.copied"), true));
            copyNote.setDisable(e.getNotes().isEmpty());
            menu.getItems().add(copyNote);
        } else {
            MenuItem copyAccount = item.apply(tr("detail.copy.account"),
                    () -> copyToClipboard(e.getAccount(), tr("status.login.copied"), false));
            copyAccount.setDisable(e.getAccount().isBlank());
            menu.getItems().addAll(copyAccount, item.apply(tr("detail.copy.password"), () -> onCopy(e)));
            com.revolkov.vault.service.SiteUrl.browsable(e.getUrl()).ifPresent(uri ->
                    menu.getItems().add(item.apply(tr("detail.open.site"), () -> Widgets.openExternal(uri))));
        }
        menu.getItems().addAll(new SeparatorMenuItem(),
                item.apply(tr("edit.short"), () -> { select.run(); onEdit(); }),
                item.apply(tr("detail.duplicate"), () -> { select.run(); duplicateSelected(); }),
                item.apply(tr(e.isFavorite() ? "favorite.remove" : "favorite.add"), () -> toggleFavorite(e)),
                new SeparatorMenuItem(),
                item.apply(tr("button.delete"), () -> trashEntry(e)));
        menu.getItems().get(menu.getItems().size() - 1).getStyleClass().add("menu-item-danger");
        return menu;
    }

    /** Célula cujo menu do botão direito está aberto (destaque, sem selecionar). */
    private static final javafx.css.PseudoClass MENU_TARGET = javafx.css.PseudoClass.getPseudoClass("menu-target");

    private ListCell<PasswordEntry> credentialCell() {
        ListCell<PasswordEntry> cell = new ListCell<>() {
            @Override
            protected void updateItem(PasswordEntry e, boolean empty) {
                super.updateItem(e, empty);
                if (empty || e == null) {
                    setGraphic(null);
                    setText(null);
                    setContextMenu(null);
                    return;
                }
                Region mono = Widgets.avatar(e, "monogram");
                Label name = new Label(e.getService());
                name.getStyleClass().add("cell-name");
                Widgets.tooltipWhenTruncated(name);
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
                    Label acc = new Label(AccountMask.mask(e.getAccount()));
                    acc.getStyleClass().add("cell-account");
                    Widgets.tooltipWhenTruncated(acc);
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
                        ? e.getService() + ", " + AccountMask.mask(e.getAccount()) : e.getService();
                setAccessibleText(e.isFavorite() ? spoken + ", " + tr("favorite.spoken") : spoken);
                setGraphic(row);
                setText(null);
                ContextMenu menu = credentialMenu(e);
                menu.setOnShowing(ev -> pseudoClassStateChanged(MENU_TARGET, true));
                menu.setOnHidden(ev -> pseudoClassStateChanged(MENU_TARGET, false));
                setContextMenu(menu);
            }
        };
        // O botão direito não seleciona: só abre o menu (ver credentialMenu).
        cell.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, ev -> {
            if (ev.getButton() == javafx.scene.input.MouseButton.SECONDARY) {
                ev.consume();
            }
        });
        return cell;
    }

    private void renderDetail(PasswordEntry e) {
        if (detailArea == null) {
            return;
        }
        detailPane.stopTicker(); // o código da credencial anterior para de atualizar
        Region content;
        if (form.isOpen()) {
            content = form.build();
        } else if (e == null) {
            Label empty = new Label(tr("detail.empty"));
            empty.getStyleClass().add("empty-title");
            content = new StackPane(empty);
        } else {
            content = detailPane.build(e);
        }
        if (vaultCompact && (form.isOpen() || e != null)) {
            Button back = new Button("←  " + tr("detail.back"));
            back.getStyleClass().add("button-ghost");
            back.setOnAction(a -> {
                if (!confirmLeaveForm()) {
                    return; // cancelou: continua no formulário, com o que digitou
                }
                form.markClosed();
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
        form.startNew();
        renderDetail(null);
        refreshVaultLayout();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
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
        if (!form.isOpen()) {
            return true;
        }
        if (!form.isDirty()) {
            form.discard();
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
                if (!form.save()) {
                    return false; // validação falhou: segue no formulário
                }
            } finally {
                switchGuardActive = false;
            }
            return true;
        }
        if (choice == discard) {
            form.discard();
            return true;
        }
        return false;
    }

    @Override
    public void duplicateSelected() {
        PasswordEntry e = selectedEntry();
        if (e == null) {
            return;
        }
        form.startCopyOf(e);
        renderDetail(null);
        refreshVaultLayout();
    }

    @Override
    public Region fieldBlock(String label, Node field) {
        Label l = new Label(label);
        l.getStyleClass().add("field-label");
        // O leitor de tela anuncia o campo pelo rótulo ("Serviço"), não pelo
        // texto de exemplo dentro dele. Num bloco composto, vale o 1º controle.
        // Só campos de entrada: um botão já tem o próprio texto.
        java.util.function.Predicate<Node> input = n -> n instanceof TextInputControl
                || n instanceof ComboBoxBase<?> || n instanceof Spinner<?>;
        Node target = input.test(field) ? field
                : field instanceof javafx.scene.Parent parent
                ? parent.getChildrenUnmodifiable().stream().filter(input).findFirst().orElse(null) : null;
        if (target != null) {
            l.setLabelFor(target);
        }
        VBox b = new VBox(3, l, field);
        b.getStyleClass().add("field-block");
        return b;
    }

    // ------------------------------------------------------------------
    // Páginas secundárias da navegação.
    // ------------------------------------------------------------------

    /** Vai para "Meu cofre" com esta credencial selecionada e visível. */
    @Override
    public void openInVault(PasswordEntry e) {
        showNav("vault");
        if (credentialList != null && entries.contains(e)) {
            credentialList.getSelectionModel().select(e);
            credentialList.scrollTo(e);
            credentialList.requestFocus();
        }
    }

    private String formatDateTime(long epochMillis) {
        return java.time.LocalDateTime
                .ofInstant(java.time.Instant.ofEpochMilli(epochMillis), java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter
                        .ofLocalizedDateTime(java.time.format.FormatStyle.SHORT)
                        .withLocale(language));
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
        boolean discardedEdit = form.isOpen() && form.isDirty();
        // Antes de largar o cofre: backup automático do que já está SALVO
        // (a edição em aberto não entra — ela nem foi gravada no cofre).
        runAutoBackup();
        // Tudo o que é visível ou copiável sai ANTES do diálogo de desbloqueio
        // abrir: a janela principal continua atrás dele, e um formulário
        // aberto mostraria a senha digitada para quem chegasse ao computador.
        // (O que estava sendo digitado e não foi salvo se perde — é o preço de
        // bloquear; salvar sem a pessoa pedir seria pior.)
        form.discard();
        clearClipboardIfOurs();
        leak.session.invalidate(); // resultado que chegar depois é descartado
        leak.cancelRequested.set(true); // e a consulta em andamento para logo
        leak.running.set(false);
        showNotice(null);
        storage = null;
        dropBridgeConnections(); // as sessões da extensão caem junto com o cofre
        entries.clear();
        revealedEntries.clear();
        detailPane.forget();
        leak.forgetResults();
        showLockedView();
        if (vaultOpening.unlockExistingVault() && storage != null) {
            entries.setAll(storage.loadAll());
            // O mesmo aviso da abertura: desbloquear de novo também pode cair
            // no vault.bak se o vault.dat tiver se danificado nesse meio-tempo.
            vaultOpening.warnIfOpenedFromBackup();
            if (discardedEdit) {
                showInfo(tr("lock.discarded.header"), tr("lock.discarded.body"));
            }
            // Na prática já deve ter sido resolvido no primeiro desbloqueio
            // desta execução (ver setUpVault) — chamado de novo aqui só por
            // segurança; o próprio método não faz nada se já foi oferecida.
            vaultOpening.offerRecoveryPhraseRetrofitIfNeeded();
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
        Dialogs.setWrappingContent(alert, tr("trial.expired.content")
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
        dialog.getDialogPane().setContent(new VBox(10, field, error, Widgets.screenReaderLabel(tr("prompt.master"), field)));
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
                    new BackupActions(this).showCreated(file, false);
                    showInfo(tr("trial.export.done.header"), tr("trial.export.done.body"));
                    return;
                } catch (PasswordStorage.BackupNotRecordedException e) {
                    new BackupActions(this).showCreated(file, true); // o arquivo existe e confere
                    showInfo(tr("trial.export.done.header"), tr("trial.export.done.body"));
                    return;
                } catch (IOException e) {
                    AppLog.plain("falha ao criar a cópia de saída do build vencido", e);
                    showError(new BackupActions(this).failureText(e, file)); // e tenta outro local
                }
            }
        } finally {
            storage = null;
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
        Label hint = new Label(tr("lock.view.hint"));
        hint.setGraphic(AppIcons.icon(AppIcons.LOCK, 16));
        hint.setGraphicTextGap(8);
        hint.getStyleClass().add("empty-hint");
        StackPane empty = new StackPane(hint);
        empty.getStyleClass().add("detail-area");
        pageHost.setCenter(empty);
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
        long ticket = leak.session.tryStart();
        if (ticket == LeakCheckSession.NONE) {
            setStatus(tr("leakcheck.running"), false);
            return;
        }
        // senha distinta -> credenciais que a usam (cada senha é consultada uma vez)
        Map<String, List<PasswordEntry>> byPassword = toCheck.stream()
                .collect(Collectors.groupingBy(PasswordEntry::getPassword));
        leak.cancelRequested.set(false);
        leak.progressDone.set(0);
        leak.progressTotal.set(byPassword.size());
        leak.running.set(true);
        securityPage.refreshResult();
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
                    if (leak.cancelRequested.get()) {
                        // Cancelado: nada parcial é gravado nem mostrado como
                        // resultado — o resumo anterior continua valendo.
                        Platform.runLater(() -> {
                            if (finishLeakCheck(ticket)) {
                                setStatus(tr("leakcheck.cancelled"), false);
                                securityPage.refreshResult();
                            }
                        });
                        return;
                    }
                    long count = pwnedPasswordsClient.prevalence(pwGroup.getKey());
                    int progress = ++done;
                    Platform.runLater(() -> leak.progressDone.set(progress));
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
                        leak.lastAttemptFailed = true;
                        leak.lastFailedAt = System.currentTimeMillis();
                        // Faixa persistente (não a barra de 8 s): a falha precisa
                        // ser vista, senão parece que a verificação nem rodou.
                        showNotice(tr("leakcheck.failed.notice", formatDateTime(leak.lastFailedAt)), "vault"::equals);
                        securityPage.refreshResult();
                        if (!form.isOpen() && selectedEntry() != null && "vault".equals(currentNav)) {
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
                leak.counts.putAll(results);
                leak.checkedAtThisSession = checkedAt;
                if (leak.lastAttemptFailed && noticeText != null
                        && noticeText.equals(tr("leakcheck.failed.notice", formatDateTime(leak.lastFailedAt)))) {
                    showNotice(null); // a falha anterior foi resolvida
                }
                leak.lastAttemptFailed = false;
                leak.lastFailedAt = 0;
                if (!form.isOpen() && selectedEntry() != null && results.containsKey(selectedEntry())) {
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
                securityPage.refreshResult();
            });
        }, "leak-check");
        worker.setDaemon(true);
        worker.start();
    }

    /** Fecha a verificação do ingresso; true = aplicar o resultado (mesma sessão). */
    private boolean finishLeakCheck(long ticket) {
        boolean current = leak.session.finish(ticket);
        leak.running.set(leak.session.isRunning());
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

    private void switchLanguage(String code) {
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
     * Monta a parte de baixo da tela: campo de busca, tabela de credenciais
     * salvas e os botões de ação (Editar / Ver senha / Excluir).
     */

    // ------------------------------------------------------------------
    // A partir daqui: métodos "on..." — o que acontece quando o usuário
    // clica em cada botão. Essa é a LÓGICA do app.
    // ------------------------------------------------------------------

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
        form.startEdit(selected);
        setStatus(tr("status.editing", selected.getService()), false);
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
            if (!masterDialogs.askMasterPassword(tr("confirm.header"))) {
                return; // usuário cancelou ou errou a senha mestre
            }
            revealedEntries.add(selected);
            setStatus(tr("status.revealed", selected.getService()), true);
        }
        if (!form.isOpen()) {
            renderDetail(selected);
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
        trashEntry(selected);
    }

    /** Move uma credencial para a lixeira (com confirmação), esteja ela selecionada ou não. */
    private void trashEntry(PasswordEntry selected) {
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
        form.markClosed();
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
        Dialogs.setWrappingContent(alert, tr("delete.content"));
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
        if (!masterDialogs.askMasterPassword(tr("confirm.header.copy"))) {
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
        copyToClipboard(value, tr("status.copied", clipboardDelay(UserPreferences.loadClipboardClearSeconds())), true);
    }

    /** "30 s" / "1 min" / "2 min" / "5 min" no idioma atual. */
    private String clipboardDelay(int seconds) {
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
     * zero = DWORD 0 = "não incluir". Sem código nativo.
     *
     * Os dois primeiros são para gerenciadores de área de transferência de
     * outros fabricantes ("Clipboard Viewer Ignore" é a marca antiga que o
     * Ditto e outros conferem; o KeePass usa a mesma lista). Programas que não
     * respeitam nenhum desses formatos podem guardar a cópia mesmo assim (o
     * texto de ajuda em Configurações avisa).
     */
    private static final List<String> WINDOWS_NO_HISTORY_FORMATS = List.of(
            "ExcludeClipboardContentFromMonitorProcessing",
            "Clipboard Viewer Ignore",
            "CanIncludeInClipboardHistory",
            "CanUploadToCloudClipboard");

    /**
     * O equivalente no Linux: o Klipper (KDE) e outros históricos de área de
     * transferência ignoram a cópia que traz este tipo com o valor "secret".
     * O mesmo limite vale aqui: programas que não conferem a marca guardam a cópia.
     */
    private static final String LINUX_NO_HISTORY_FORMAT = "x-kde-passwordManagerHint";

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
        } else if (keepOutOfHistory && LINUX) {
            content.put(dataFormat(LINUX_NO_HISTORY_FORMAT),
                    java.nio.ByteBuffer.wrap("secret".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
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
    private boolean persist(List<PasswordEntry> updated, List<PasswordEntry> trash, boolean withTrash) {
        try {
            storage.saveAll(updated, trash);
            return true;
        } catch (IOException | RuntimeException e) {
            AppLog.plain("falha ao gravar o cofre; nenhuma alteração aplicada", e);
            showError(tr("error.save.failed", String.valueOf(e.getMessage())));
            return false;
        }
    }

    /**
     * Pega a trava de instância única da pasta do cofre. Mantida num campo
     * estático até o processo terminar (o sistema operacional solta sozinho).
     * Devolve false se outra instância já está aberta — depois de avisar.
     *
     * Sem trava o app NÃO abre: se nem o arquivo de trava pôde ser criado
     * (pasta sem permissão, antivírus segurando o arquivo, disco removido),
     * não há como saber se outra janela está usando o cofre, e abrir assim
     * deixaria passar justamente o caso que a trava existe para impedir. A
     * pessoa vê o motivo e pode tentar de novo.
     */
    private boolean acquireInstanceLock() {
        Path folder = PasswordStorage.defaultDirectory();
        while (true) {
            try {
                instanceLock = VaultLock.tryAcquire(folder);
                break;
            } catch (IOException | RuntimeException e) {
                AppLog.plain("não foi possível criar a trava de instância única", e);
                if (!retryInstanceLock(folder)) {
                    return false;
                }
            }
        }
        if (instanceLock != null) {
            return true;
        }
        Alert alert = new Alert(Alert.AlertType.WARNING);
        alert.setTitle(APP_NAME);
        alert.setHeaderText(tr("instance.running.header"));
        Dialogs.setWrappingContent(alert, tr("instance.running.content"));
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        alert.showAndWait();
        return false;
    }

    /** "Não deu para criar a trava": true = tentar de novo; false = fechar o app. */
    private boolean retryInstanceLock(Path folder) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle(APP_NAME);
        alert.setHeaderText(tr("instance.lockfail.header"));
        Dialogs.setWrappingContent(alert, tr("instance.lockfail.content", folder.toAbsolutePath().toString()));
        applyTheme(alert.getDialogPane());
        loadDialogIcon(alert);
        ButtonType retry = new ButtonType(tr("instance.lockfail.retry"), ButtonBar.ButtonData.OK_DONE);
        ButtonType close = new ButtonType(tr("button.close"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(retry, close);
        return alert.showAndWait().orElse(close) == retry;
    }

    /** Texto traduzido para um cofre que existe mas não pôde ser lido. */
    @Override
    public String vaultFileErrorText(PasswordStorage.VaultFileException e) {
        return switch (e.reason()) {
            case NEWER_VERSION -> tr("error.vault.newer");
            case IO -> tr("error.vault.io", String.valueOf(e.getMessage()));
            default -> tr("error.vault.corrupt");
        };
    }

    private static final boolean LINUX = System.getProperty("os.name", "").startsWith("Linux");

    /** Ajustes de fonte do Linux (linux.css), por cima do tema. */
    private void applyPlatformStyles(javafx.collections.ObservableList<String> stylesheets) {
        if (LINUX) {
            stylesheets.add(getClass().getResource("/linux.css").toExternalForm());
        }
    }

    /** Aplica o mesmo tema escuro (style.css) em janelas de diálogo/alerta. */
    private void applyTheme(Scene targetScene) {
        targetScene.getStylesheets().setAll(getClass().getResource("/style.css").toExternalForm());
        if (!darkMode) {
            targetScene.getStylesheets().add(getClass().getResource("/light.css").toExternalForm());
        }
        applyPlatformStyles(targetScene.getStylesheets());
    }

    private void applyTheme(DialogPane pane) {
        pane.getStylesheets().setAll(getClass().getResource("/style.css").toExternalForm());
        if (!darkMode) {
            pane.getStylesheets().add(getClass().getResource("/light.css").toExternalForm());
        }
        applyPlatformStyles(pane.getStylesheets());
    }

    /** Atalho pra mostrar uma janelinha de erro simples, já com o tema aplicado. */
    private void showError(String message) {
        dialogs.error(message);
    }

    /** Igual a showInfo, mas com ícone de aviso. */
    private void showWarning(String header, String message) {
        dialogs.warning(header, message);
    }

    /** Atalho pra mostrar uma janelinha informativa simples, já com o tema aplicado. */
    private void showInfo(String header, String message) {
        dialogs.info(header, message);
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

    // ------------------------------------------------------------------
    // AppContext: o que as páginas separadas (TrashPage, HelpPage...) e os
    // diálogos (Dialogs) podem pedir ao app.
    // ------------------------------------------------------------------

    @Override
    public String text(String key, Object... args) {
        return args.length == 0 ? tr(key) : tr(key, args);
    }

    @Override
    public PasswordStorage storage() {
        return storage;
    }

    @Override
    public ObservableList<PasswordEntry> entries() {
        return entries;
    }

    @Override
    public boolean persist(List<PasswordEntry> active, List<PasswordEntry> trash) {
        return persist(active, trash, true);
    }

    @Override
    public void status(String message, boolean success) {
        setStatus(message, success);
    }

    @Override
    public void navigate(String pageId) {
        showNav(pageId);
    }

    @Override
    public void styleDialog(Dialog<?> dialog) {
        applyTheme(dialog.getDialogPane());
        loadDialogIcon(dialog);
    }

    @Override
    public String dateTime(long epochMillis) {
        return formatDateTime(epochMillis);
    }

    @Override
    public Region avatar(PasswordEntry entry, String sizeStyleClass) {
        return Widgets.avatar(entry, sizeStyleClass);
    }

    @Override
    public void tipWhenTruncated(Label label) {
        Widgets.tooltipWhenTruncated(label);
    }

    @Override
    public VBox pageBody() {
        VBox b = new VBox(12);
        b.getStyleClass().add("page-body");
        return b;
    }

    @Override
    public boolean persistActive(List<PasswordEntry> active) {
        return persist(active);
    }

    @Override
    public void replaceEntries(List<PasswordEntry> updated) {
        revealedEntries.clear();
        entries.setAll(updated);
    }

    @Override
    public boolean darkMode() {
        return darkMode;
    }

    @Override
    public void setDarkMode(boolean dark) {
        if (dark != darkMode) {
            darkMode = dark;
            applyTheme(scene);
            UserPreferences.saveDarkMode(darkMode);
        }
    }

    @Override
    public Locale language() {
        return language;
    }

    @Override
    public void changeLanguage(String code) {
        switchLanguage(code);
    }

    @Override
    public boolean browserBridgeRunning() {
        return bridgeServer != null;
    }

    @Override
    public boolean setBrowserBridgeEnabled(boolean enabled) {
        UserPreferences.saveBrowserBridgeEnabled(enabled);
        if (!enabled) {
            stopBrowserBridge();
            // App instalado: tira o registro dos navegadores também. (No
            // desenvolvimento o registro é do script e fica como está.)
            if (com.revolkov.vault.bridge.HostRegistration.installedRelay().isPresent()) {
                try {
                    com.revolkov.vault.bridge.HostRegistration.unregisterCurrentUser();
                } catch (IOException | RuntimeException e) {
                    AppLog.plain("remover o registro do host nativo falhou", e);
                }
            }
            bridgeHostState = "off";
            return true;
        }
        return startBrowserBridge();
    }

    /** Abre a porta local da extensão. false = não deu (fica registrado no log). */
    private boolean startBrowserBridge() {
        if (bridgeServer != null) {
            return true;
        }
        try {
            bridgeServer = BridgeServer.start(
                    BridgeConfig.connectionFile(PasswordStorage.defaultDirectory()),
                    new BridgeServer.AppState() {
                        @Override public boolean vaultUnlocked() {
                            return storage != null;
                        }
                        @Override public String appVersion() {
                            return com.revolkov.vault.service.AppVersion.get();
                        }
                        @Override public List<com.revolkov.vault.service.BrowserPairing> pairings() {
                            return browserPairings.current();
                        }
                        @Override public java.util.concurrent.CompletableFuture<Boolean> approvePairing(
                                com.revolkov.vault.service.BrowserPairing pairing, String sas) {
                            return browserPairings.approve(pairing, sas);
                        }
                        @Override public List<BridgeServer.LoginSummary> findLogins(String pageUrl) {
                            return browserFill.find(pageUrl);
                        }
                        @Override public Optional<BridgeServer.LoginSecret> loginForFill(String id, String pageUrl) {
                            return browserFill.fill(id, pageUrl);
                        }
                        @Override public String saveLogin(String pageUrl, String account, String password, boolean commit) {
                            return browserFill.save(pageUrl, account, password, commit);
                        }
                    },
                    e -> AppLog.plain("integração com o navegador: erro no socket", e));
            registerBrowserHost();
            return true;
        } catch (IOException | RuntimeException e) {
            AppLog.plain("integração com o navegador não iniciou", e);
            return false;
        }
    }

    /**
     * App instalado: registra (de novo, a cada abertura) o revolkov-bridge.exe
     * nos navegadores — assim o registro acompanha atualizações e mudança de
     * pasta. Rodando pelo Maven não há o .exe: o registro é o do script.
     * Fora da thread da tela (reg.exe leva alguns décimos de segundo).
     */
    private void registerBrowserHost() {
        java.util.Optional<Path> relay = com.revolkov.vault.bridge.HostRegistration.installedRelay();
        if (relay.isEmpty()) {
            bridgeHostState = "dev";
            return;
        }
        bridgeHostState = "pending";
        Thread.ofVirtual().start(() -> {
            try {
                com.revolkov.vault.bridge.HostRegistration.registerCurrentUser(relay.get());
                bridgeHostState = "registered";
            } catch (IOException | RuntimeException e) {
                AppLog.plain("registro do host nativo nos navegadores falhou", e);
                bridgeHostState = "failed";
            }
        });
    }

    @Override
    public String browserHostState() {
        return bridgeHostState;
    }

    /** Cofre bloqueado ou pareamento removido: nenhuma sessão aberta da extensão continua. */
    private void dropBridgeConnections() {
        if (bridgeServer != null) {
            bridgeServer.dropConnections();
        }
    }

    @Override
    public BrowserPairings browserPairings() {
        return browserPairings;
    }

    private void stopBrowserBridge() {
        if (bridgeServer != null) {
            bridgeServer.close();
            bridgeServer = null;
        }
    }

    @Override
    public void autoLockChanged() {
        armIdleLock();
    }

    @Override
    public boolean showAccountInList() {
        return showAccountInList;
    }

    @Override
    public void setShowAccountInList(boolean show) {
        showAccountInList = show;
        UserPreferences.saveShowAccountInList(show);
        if (credentialList != null) {
            credentialList.refresh(); // refaz as linhas já existentes
        }
    }

    @Override
    public String clipboardDelayText(int seconds) {
        return clipboardDelay(seconds);
    }

    @Override
    public boolean confirmMasterPassword(String header) {
        return masterDialogs.askMasterPassword(header);
    }

    @Override
    public Stage window() {
        return primaryStage;
    }

    @Override
    public Dialogs dialogs() {
        return dialogs;
    }

    @Override
    public void refreshIfShown(String pageId) {
        if (pageId.equals(currentNav)) {
            showNav(pageId);
        }
    }

    @Override
    public void vaultRestored(PasswordStorage restored) {
        storage = restored;
        // O cofre restaurado tem outra chave: o atalho do Windows Hello não vale para ele.
        com.revolkov.vault.service.HelloUnlock.disable(hello);
        // As extensões pareadas também não valem para o cofre restaurado.
        browserPairings.revokeAll();
        entries.setAll(restored.loadAll());
        // As credenciais antigas (reveladas nesta sessão) não existem
        // mais como objetos na lista nova — IdentityHashMap nunca ia
        // "confundir" um objeto diferente com outro, mas não faz
        // sentido guardar referências a algo que já foi substituído.
        revealedEntries.clear();
        leak.forgetResults();
        if ("vault".equals(currentNav) || "backup".equals(currentNav)) {
            showNav(currentNav); // o estado do backup é o do cofre restaurado
        }
    }

    @Override
    public void updateEntries(List<PasswordEntry> updated) {
        entries.setAll(updated);
        revealedEntries.removeIf(x -> updated.stream().noneMatch(u -> u == x));
    }

    @Override
    public void checkLeaks(List<PasswordEntry> toCheck) {
        runLeakCheck(toCheck);
    }

    @Override
    public PasswordStrengthEvaluator strengthEvaluator() {
        return strengthEvaluator;
    }

    @Override
    public void changeMasterPassword() {
        masterDialogs.onChangeMasterPassword();
    }

    @Override
    public void showRecoveryPhrase(List<String> words) {
        new RecoveryPhraseScreen(this).showRecoveryPhraseScreen(words);
    }

    @Override
    public void editSelected() {
        onEdit();
    }

    @Override
    public void deleteSelected() {
        onDelete();
    }

    @Override
    public void filterByTag(String tag) {
        setVaultFilter(tag);
    }

    @Override
    public void toggleReveal() {
        onReveal();
    }

    @Override
    public void copyPassword(PasswordEntry entry) {
        onCopy(entry);
    }

    @Override
    public void copyText(String value, String successMessage, boolean autoClear) {
        copyToClipboard(value, successMessage, autoClear);
    }

    @Override
    public void copySecret(String value) {
        copyToClipboard(value);
    }

    @Override
    public boolean isRevealed(PasswordEntry entry) {
        return revealedEntries.contains(entry);
    }

    @Override
    public void showDetail(PasswordEntry entry) {
        renderDetail(entry);
    }

    @Override
    public boolean replaceEntry(PasswordEntry old, PasswordEntry updated) {
        int idx = -1;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i) == old) {
                idx = i;
            }
        }
        if (idx < 0) {
            return false;
        }
        List<PasswordEntry> all = new ArrayList<>(entries);
        all.set(idx, updated);
        if (!persist(all)) {
            return false; // erro já mostrado; nada mudou na tela
        }
        if (revealedEntries.remove(old)) {
            revealedEntries.add(updated);
        }
        entries.set(idx, updated);
        if (credentialList != null) {
            credentialList.getSelectionModel().select(updated);
        }
        return true;
    }

    @Override
    public PasswordEntry selected() {
        return selectedEntry();
    }

    @Override
    public void refreshLayout() {
        refreshVaultLayout();
    }

    @Override
    public void applySaved(List<PasswordEntry> removed, PasswordEntry added) {
        // Tirar a versão antiga da lista faz a seleção pular para a vizinha
        // com o formulário ainda aberto — não é a pessoa trocando de
        // credencial, então nada de "Salvar alterações?" (showSaved seleciona
        // a salva logo depois).
        boolean wasGuarded = switchGuardActive;
        switchGuardActive = true;
        try {
            for (PasswordEntry old : removed) {
                entries.remove(old);
                revealedEntries.remove(old);
            }
            entries.add(added);
        } finally {
            switchGuardActive = wasGuarded;
        }
    }

    @Override
    public void showSaved(PasswordEntry entry) {
        if (credentialList != null) {
            pageSubtitle.setText(vaultCountText());
            credentialList.getSelectionModel().select(entry);
            renderDetail(entry);
            refreshVaultLayout();
        }
    }

    @Override
    public void warnDuplicatePassword(String service, String otherServices) {
        showDuplicatePasswordWarning(service, otherServices);
    }

    @Override
    public void setStorage(PasswordStorage opened) {
        storage = opened;
    }

    @Override
    public com.revolkov.vault.service.HelloUnlock.Bridge hello() {
        return hello;
    }
}
