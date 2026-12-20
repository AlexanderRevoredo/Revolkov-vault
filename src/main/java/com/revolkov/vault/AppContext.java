package com.revolkov.vault;

import com.revolkov.vault.model.PasswordEntry;
import com.revolkov.vault.service.PasswordStorage;
import com.revolkov.vault.service.PasswordStrengthEvaluator;
import javafx.collections.ObservableList;
import javafx.scene.Node;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

import java.util.List;
import java.util.Locale;

/**
 * O que as partes da interface (páginas e diálogos separados do MainApp)
 * podem pedir ao app: textos traduzidos, o cofre aberto, gravar, mensagens,
 * navegação e os "tijolos" visuais comuns. O MainApp implementa.
 *
 * Existe para que cada página seja uma classe pequena que não enxerga o
 * resto do MainApp — só isto. Ver TrashPage, HelpPage, SettingsPage,
 * BackupPage, SecurityPage, DetailPane, CredentialForm e Dialogs.
 */
interface AppContext {

    /** Texto traduzido (messages_XX.properties), com {0}, {1}... preenchidos. */
    String text(String key, Object... args);

    /** O cofre aberto, ou null com o cofre bloqueado. */
    PasswordStorage storage();

    /** O cofre acabou de abrir (desbloqueio, criação, recuperação). Ver VaultOpening. */
    void setStorage(PasswordStorage opened);

    /** As credenciais ativas mostradas na tela (só muda depois de gravar). */
    ObservableList<PasswordEntry> entries();

    /** Grava credenciais ativas e lixeira; mostra o erro e devolve false se falhar. */
    boolean persist(List<PasswordEntry> active, List<PasswordEntry> trash);

    /** Mensagem na barra de status (true = sucesso). */
    void status(String message, boolean success);

    /** Vai para uma página da navegação ("vault", "trash", "help"...). */
    void navigate(String pageId);

    /** Aplica o tema atual e o ícone do app a um diálogo. */
    void styleDialog(Dialog<?> dialog);

    /** Data e hora no formato do idioma do app. */
    String dateTime(long epochMillis);

    /** Selo da credencial (iniciais coloridas, ou o ícone de nota). */
    Region avatar(PasswordEntry entry, String sizeStyleClass);

    /** Dica com o texto inteiro quando o rótulo foi cortado com "...". */
    void tipWhenTruncated(Label label);

    /** Corpo padrão de uma página (espaçamento e largura máxima). */
    VBox pageBody();

    /** Bloco "rótulo em cima, campo embaixo" (com o rótulo ligado ao campo para leitor de tela). */
    Region fieldBlock(String label, Node field);

    /** Grava só as credenciais ativas; a lixeira continua como está. */
    boolean persistActive(List<PasswordEntry> active);

    /** Atalhos trocados na Ajuda: reaplica na janela e, se ligado, no atalho global. */
    void shortcutsChanged();

    /** Preenchimento em outros programas (atalho global) ligado? */
    boolean autoTypeEnabled();

    /** Liga/desliga o preenchimento em outros programas; false se não deu para registrar o atalho. */
    boolean setAutoTypeEnabled(boolean enabled);

    /** Troca a lista da tela por {@code updated} (já gravada) e esquece senhas reveladas. */
    void replaceEntries(List<PasswordEntry> updated);

    // --- Configurações ---

    boolean darkMode();

    /** Troca o tema na hora e grava a preferência. */
    void setDarkMode(boolean dark);

    Locale language();

    /** Troca o idioma ("pt", "en", "es") e reconstrói a janela. */
    void changeLanguage(String code);

    /** A integração com o navegador está ligada e o socket aberto. */
    boolean browserBridgeRunning();

    /** Liga/desliga a integração com o navegador (grava a escolha). false = ligar falhou. */
    boolean setBrowserBridgeEnabled(boolean enabled);

    /** Registro do componente nos navegadores: "off", "dev", "pending", "registered" ou "failed". */
    String browserHostState();

    /** Extensões de navegador pareadas com o cofre. */
    BrowserPairings browserPairings();

    /** O prazo do bloqueio automático mudou: reinicia a contagem. */
    void autoLockChanged();

    boolean showAccountInList();

    /** Mostrar a conta embaixo do nome na lista; grava e redesenha a lista. */
    void setShowAccountInList(boolean show);

    /** "30 s" / "1 min" no idioma atual. */
    String clipboardDelayText(int seconds);

    // --- Backups ---

    /**
     * Pede a senha mestre do cofre aberto de novo, antes de algo sensível;
     * {@code header} (já traduzido) diz para quê. false = cancelou.
     */
    boolean confirmMasterPassword(String header);

    /** A janela principal (dona dos seletores de arquivo); null antes de ela existir. */
    Stage window();

    /** Janelas simples de erro, aviso e informação. */
    Dialogs dialogs();

    /** Redesenha a página {@code pageId} se for ela que está na tela. */
    void refreshIfShown(String pageId);

    /** Um backup foi restaurado por cima do cofre: passa a usar o cofre novo e esquece o estado do antigo. */
    void vaultRestored(PasswordStorage restored);

    /** Troca a lista da tela por {@code updated} (já gravada); senhas reveladas que continuam na lista continuam reveladas. */
    void updateEntries(List<PasswordEntry> updated);

    /** Texto traduzido para um cofre (ou backup) que existe mas não pôde ser lido. */
    String vaultFileErrorText(PasswordStorage.VaultFileException e);

    // --- Segurança ---

    /** Verifica vazamentos das senhas dadas, em segundo plano (resultado na barra e na página Segurança). */
    void checkLeaks(List<PasswordEntry> toCheck);

    /** O medidor de força usado no formulário (para a lista de senhas fracas). */
    PasswordStrengthEvaluator strengthEvaluator();

    /** Vai para "Meu cofre" com esta credencial selecionada e visível. */
    void openInVault(PasswordEntry entry);

    /** "Trocar senha mestre…" (com as janelas e a cópia automática depois). */
    void changeMasterPassword();

    /** Tela que mostra a frase de recuperação recém-gerada e pede para a pessoa guardá-la. */
    void showRecoveryPhrase(List<String> words);

    // --- Painel de detalhes ---

    /** Abre o formulário de edição da credencial selecionada. */
    void editSelected();

    /** Abre o formulário de uma cópia da credencial selecionada. */
    void duplicateSelected();

    /** Manda a credencial selecionada para a lixeira (com confirmação). */
    void deleteSelected();

    /** Marca/desmarca como favorita, grava e redesenha. */
    void toggleFavorite(PasswordEntry entry);

    /** Filtra a lista por esta etiqueta. */
    void filterByTag(String tag);

    /** Mostrar/ocultar a senha da credencial selecionada (mostrar pede a senha mestre). */
    void toggleReveal();

    /** "Copiar senha" (pede a senha mestre; sai da área de transferência no prazo). */
    void copyPassword(PasswordEntry entry);

    /** Copia um texto e mostra {@code successMessage}; {@code autoClear} = tirar da área de transferência no prazo. */
    void copyText(String value, String successMessage, boolean autoClear);

    /** Copia um valor secreto já autorizado (senha anterior, campo oculto), como uma senha. */
    void copySecret(String value);

    /** A senha desta credencial está revelada no painel? */
    boolean isRevealed(PasswordEntry entry);

    /** Redesenha o painel direito para esta credencial (null = vazio). */
    void showDetail(PasswordEntry entry);

    /**
     * Troca {@code old} por {@code updated} no cofre (grava), na lista da tela e
     * na seleção. false = não gravou (erro já mostrado) ou {@code old} não está mais na lista.
     */
    boolean replaceEntry(PasswordEntry old, PasswordEntry updated);

    // --- Formulário ---

    /** A credencial selecionada na lista (null = nenhuma). */
    PasswordEntry selected();

    /** Refaz o arranjo lista/painel (na janela estreita, mostra um ou outro). */
    void refreshLayout();

    /** Depois de gravar: tira {@code removed} da lista da tela (e das reveladas) e põe {@code added}. */
    void applySaved(List<PasswordEntry> removed, PasswordEntry added);

    /** Depois de salvar e fechar o formulário: seleciona e mostra a credencial salva. */
    void showSaved(PasswordEntry entry);

    /** Faixa "esta senha também é usada em …" depois de salvar. */
    void warnDuplicatePassword(String service, String otherServices);

    // --- Windows Hello ---

    /** A ponte com o Windows Hello (ver HelloUnlock). */
    com.revolkov.vault.service.HelloUnlock.Bridge hello();
}
