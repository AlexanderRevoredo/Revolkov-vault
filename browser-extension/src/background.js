// REVOLKOV VAULT — background da extensão (service worker no Chromium,
// página de eventos no Firefox; o mesmo arquivo serve aos dois).
//
// É o ÚNICO ponto da extensão que fala com o app (pelo host nativo
// "com.revolkov.vault"). Regras:
//  - só atende mensagens da PRÓPRIA popup da extensão: nada de páginas,
//    scripts de conteúdo ou outras extensões (ver isOwnPopup);
//  - não registra listeners externos (onMessageExternal / onConnectExternal):
//    outra extensão não tem com quem falar aqui, e no Chromium o manifesto
//    ainda fecha externally_connectable;
//  - o pareamento guarda só a chave de pareamento, importada como NÃO
//    extraível, no IndexedDB da própria extensão;
//  - toda conversa com o app depois do pareamento é cifrada e numerada
//    (sessão nova a cada conexão; ver crypto.js);
//  - a busca usa a URL da aba ativa (permissão activeTab: só depois que a
//    pessoa clica no ícone); o preenchimento só acontece quando ela escolhe
//    uma credencial, só no quadro principal e só se a origem não mudou.
"use strict";

if (typeof RevolkovCrypto === "undefined" && typeof importScripts === "function") {
  importScripts("crypto.js"); // Chromium: o service worker carrega um arquivo só
}

const api = globalThis.browser ?? globalThis.chrome;
const C = RevolkovCrypto;
const HOST = "com.revolkov.vault";
const TIMEOUT_MS = 8000;
const PAIR_TIMEOUT_MS = 130000; // o app espera 120 s pela aprovação
const KNOWN_STATES = new Set(["unlocked", "locked", "app-closed", "refused"]);

// ---------------------------------------------------------------------------
// Guarda do pareamento (IndexedDB: guarda CryptoKey não extraível)
// ---------------------------------------------------------------------------

function db() {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open("revolkov-vault", 1);
    req.onupgradeneeded = () => req.result.createObjectStore("pairing");
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

async function storeOp(mode, fn) {
  const d = await db();
  try {
    return await new Promise((resolve, reject) => {
      const tx = d.transaction("pairing", mode);
      const req = fn(tx.objectStore("pairing"));
      tx.oncomplete = () => resolve(req && req.result);
      tx.onerror = () => reject(tx.error);
    });
  } finally {
    d.close();
  }
}

const loadPairing = () => storeOp("readonly", (s) => s.get("current"));
const savePairing = (p) => storeOp("readwrite", (s) => s.put(p, "current"));
const forgetPairing = () => storeOp("readwrite", (s) => s.delete("current"));

// ---------------------------------------------------------------------------
// Porta com o host nativo
// ---------------------------------------------------------------------------

let port = null;
let nextId = 1;
const pending = new Map();
let session = null; // { pairingId, label, e2a, a2e, seqOut, seqIn }

function finish(id, result) {
  const p = pending.get(id);
  if (!p) return;
  pending.delete(id);
  clearTimeout(p.timer);
  p.resolve(result);
}

function openPort() {
  if (port) return port;
  const p = api.runtime.connectNative(HOST);
  p.onMessage.addListener((msg) => {
    if (msg && typeof msg.id === "number") finish(msg.id, msg);
  });
  p.onDisconnect.addListener(() => {
    // Chromium: runtime.lastError; Firefox: port.error.
    const detail = (api.runtime.lastError && api.runtime.lastError.message) || (p.error && p.error.message) || "";
    for (const id of [...pending.keys()]) finish(id, { type: "status", state: "host-missing", detail });
    if (port === p) {
      port = null;
      session = null; // a sessão morre com a conexão
    }
  });
  port = p;
  return p;
}

function request(fields, timeoutMs = TIMEOUT_MS) {
  return new Promise((resolve) => {
    const id = nextId++;
    const timer = setTimeout(() => finish(id, { type: "status", state: "timeout" }), timeoutMs);
    pending.set(id, { resolve, timer });
    try {
      openPort().postMessage({ v: 1, id, ...fields });
    } catch (e) {
      finish(id, { type: "status", state: "host-missing", detail: String((e && e.message) || e) });
    }
  });
}

/** Derruba a conexão (e a sessão): a próxima mensagem abre outra do zero. */
function resetPort() {
  if (port) {
    try { port.disconnect(); } catch (e) { /* já caiu */ }
  }
  port = null;
  session = null;
}

// ---------------------------------------------------------------------------
// Pareamento
// ---------------------------------------------------------------------------

let pairing = null; // { phase: "waiting"|"done"|"error", sas?, code? } — o que a popup mostra

function browserLabel() {
  const ua = navigator.userAgent;
  const name = /Edg\//.test(ua) ? "Edge" : /OPR\//.test(ua) ? "Opera" : /Firefox\//.test(ua) ? "Firefox" : /Chrome\//.test(ua) ? "Chrome" : "?";
  const os = /Windows/.test(ua) ? "Windows" : /Mac OS/.test(ua) ? "macOS" : /Linux/.test(ua) ? "Linux" : "";
  return os ? `${name} · ${os}` : name;
}

async function runPairing() {
  pairing = { phase: "waiting" };
  try {
    const mine = await C.newKeyPair();
    const nE = C.random(C.NONCE_BYTES);
    // 1) Compromisso: o app só vê a minha chave depois de mandar a dele.
    const offer = await request({ type: "pair-start", commit: C.b64(await C.commitment(mine.pub, nE)), label: browserLabel() });
    if (offer.type !== "pair-offer") return failPairing(offer);
    const pubA = C.unb64(offer.pub, 65);
    const nA = C.unb64(offer.nonce, C.NONCE_BYTES);
    const z = await C.ecdh(mine.privateKey, pubA);
    pairing = { phase: "waiting", sas: await C.sas(z, mine.pub, pubA, nE, nA) };
    const keyBytes = await C.pairingKeyBytes(z, mine.pub, pubA, nE, nA);
    z.fill(0);
    // 2) Revela; o app mostra o mesmo código e espera a pessoa aprovar LÁ.
    const done = await request({ type: "pair-reveal", pub: C.b64(mine.pub), nonce: C.b64(nE) }, PAIR_TIMEOUT_MS);
    if (done.type !== "pair-done" || typeof done.pairingId !== "string") {
      keyBytes.fill(0);
      return failPairing(done);
    }
    const keys = await C.importPairingKey(keyBytes);
    keyBytes.fill(0);
    // 3) O app prova que chegou à MESMA chave (sem isso, alguém no meio passaria).
    if (!(await C.pairedProofOk(keys, done.pairingId, C.unb64(done.proof, 32)))) {
      return failPairing({ code: "bad-proof" });
    }
    await savePairing({ pairingId: done.pairingId, keys, createdAt: Date.now() });
    session = null;
    pairing = { phase: "done" };
  } catch (e) {
    failPairing({ code: "error" });
  }
}

function failPairing(answer) {
  const code = (answer && (answer.code || answer.state)) || "error";
  pairing = { phase: "error", code: String(code).slice(0, 40) };
  resetPort(); // estado de pareamento pela metade não fica na conexão
}

// ---------------------------------------------------------------------------
// Sessão cifrada
// ---------------------------------------------------------------------------

// Uma coisa de cada vez na conexão: os pedidos cifrados são numerados e o app
// derruba a sessão se chegarem fora de ordem (várias abas perguntam juntas).
let queue = Promise.resolve();
function exclusive(fn) {
  const run = queue.then(fn, fn);
  queue = run.catch(() => {});
  return run;
}

const ensureSession = (stored) => exclusive(() => ensureSessionNow(stored));
const sealedRequest = (inner) => exclusive(() => sealedRequestNow(inner));

async function ensureSessionNow(stored) {
  if (session && session.pairingId === stored.pairingId) return { ok: true };
  const nE = C.random(C.NONCE_BYTES);
  const r = await request({ type: "session-start", pairingId: stored.pairingId, nonce: C.b64(nE) });
  if (r.type === "session-error") return { ok: false, code: r.code };
  if (r.type !== "session-accept") return { ok: false, code: r.state || "error" };
  const nA = C.unb64(r.nonce, C.NONCE_BYTES);
  // O app prova que conhece a chave de pareamento: um impostor para aqui.
  if (!(await C.acceptProofOk(stored.keys, stored.pairingId, nE, nA, C.unb64(r.proof, 32)))) {
    resetPort();
    return { ok: false, code: "bad-proof" };
  }
  const k = await C.sessionKeys(stored.keys, stored.pairingId, nE, nA);
  session = { pairingId: stored.pairingId, e2a: k.e2a, a2e: k.a2e, seqOut: 0, seqIn: 0 };
  return { ok: true };
}

async function sealedRequestNow(inner) {
  const s = session;
  if (!s) return { type: "error", code: "session" };
  const seq = ++s.seqOut;
  const ct = await C.seal(s.e2a, C.DIR_E2A, seq, C.ascii(JSON.stringify(inner)));
  const r = await request({ type: "sealed", seq, ct: C.b64(ct) });
  if (r.type !== "sealed" || r.seq !== s.seqIn + 1) {
    resetPort();
    return r.type === "status" ? { type: "status", state: r.state } : { type: "error" };
  }
  try {
    const plain = await C.open(s.a2e, C.DIR_A2E, r.seq, C.unb64(r.ct));
    s.seqIn = r.seq;
    return JSON.parse(new TextDecoder().decode(plain));
  } catch (e) {
    resetPort(); // adulterado ou fora de ordem: recomeça do zero
    return { type: "error" };
  }
}

// ---------------------------------------------------------------------------
// O que a popup pergunta
// ---------------------------------------------------------------------------

/** Estado completo para a popup: app, pareamento e (se pareada) a sessão. */
async function currentState(tab) {
  // Durante a aprovação a conexão está ocupada esperando o app: não pergunta nada.
  if (pairing && pairing.phase === "waiting") {
    return { state: "unlocked", paired: false, pairing: { phase: "waiting", sas: pairing.sas || "" } };
  }
  const stored = await loadPairing();
  const plain = await request({ type: "status" });
  const base = sanitizeStatus(plain);
  base.paired = Boolean(stored);
  if (pairing) base.pairing = { phase: pairing.phase, code: pairing.code || "" };
  if (base.state !== "unlocked" || !stored) return base;

  const s = await ensureSession(stored);
  if (!s.ok) {
    if (s.code === "unknown-pairing") {
      await forgetPairing(); // o app removeu este pareamento
      base.paired = false;
      base.revoked = true;
    } else if (s.code === "locked") {
      base.state = "locked";
    } else {
      base.sessionError = String(s.code || "error").slice(0, 40);
    }
    return base;
  }
  const inner = await sealedRequest({ type: "status" });
  if (inner.type === "status" && KNOWN_STATES.has(inner.state)) {
    base.state = inner.state;
    base.secure = true;
    if (typeof inner.label === "string") base.label = inner.label.slice(0, 60);
  } else {
    base.sessionError = "error";
    return base;
  }
  if (base.state === "unlocked") base.site = await findForTab(tab || (await activeTab()));
  return base;
}

// ---------------------------------------------------------------------------
// Busca pelo site da aba e preenchimento
// ---------------------------------------------------------------------------

// O resultado da última busca: o preenchimento só aceita uma credencial que
// apareceu nela, para a MESMA aba e o MESMO endereço.
let lastFound = null; // { tabId, url, ids: Set }

/** A aba ativa. A URL só é visível porque a pessoa clicou no ícone (permissão activeTab). */
async function activeTab() {
  const tabs = await api.tabs.query({ active: true, currentWindow: true });
  return tabs && tabs[0];
}

function isWebPage(url) {
  return typeof url === "string" && /^https?:\/\//i.test(url);
}

async function findForTab(tab) {
  lastFound = null;
  if (!tab || !isWebPage(tab.url)) return { noSite: true };
  const r = await sealedRequest({ type: "find", url: tab.url });
  if (r.type !== "found" || !Array.isArray(r.items)) return { error: String(r.code || "error").slice(0, 40) };
  const items = r.items
    .filter((i) => i && typeof i.id === "string" && typeof i.name === "string")
    .slice(0, 50)
    .map((i) => ({ id: i.id.slice(0, 64), name: i.name.slice(0, 200), account: String(i.account || "").slice(0, 200) }));
  lastFound = { tabId: tab.id, url: tab.url, ids: new Set(items.map((i) => i.id)) };
  return { host: String(r.host || "").slice(0, 253), items };
}

/**
 * Pede ao app usuário e senha de UMA credencial e preenche a aba. Recusa se a
 * aba ou o endereço mudaram desde a busca. O script injetado ainda confere a
 * origem da página antes de escrever (a página pode ter navegado no meio).
 */
async function fillInTab(tab, id) {
  if (!lastFound || !tab || tab.id !== lastFound.tabId || tab.url !== lastFound.url || !lastFound.ids.has(id)) {
    return { ok: false, reason: "changed" };
  }
  if (!session) return { ok: false, reason: "session" };
  const r = await sealedRequest({ type: "fill", id, url: tab.url });
  if (r.type !== "credential" || typeof r.password !== "string") {
    return { ok: false, reason: String(r.code || "error").slice(0, 40) };
  }
  try {
    const results = await api.scripting.executeScript({
      target: { tabId: tab.id, frameIds: [0] },
      func: fillInPage,
      args: [new URL(tab.url).origin, typeof r.account === "string" ? r.account : "", r.password],
    });
    const res = results && results[0] && results[0].result;
    if (!res || !res.ok) return { ok: false, reason: (res && res.reason) || "no-field" };
    return { ok: true, user: Boolean(res.user), pass: Boolean(res.pass) };
  } catch (e) {
    return { ok: false, reason: "inject" };
  }
}

/**
 * Roda DENTRO da página (injetado só no quadro principal, só a pedido da
 * pessoa). Precisa ser autossuficiente: não enxerga nada deste arquivo.
 * Nunca envia o formulário — só preenche.
 */
function fillInPage(expectedOrigin, account, password) {
  if (location.origin !== expectedOrigin) return { ok: false, reason: "origin" };
  const usable = (el) => {
    if (el.disabled || el.readOnly) return false;
    const r = el.getBoundingClientRect();
    const st = getComputedStyle(el);
    return r.width > 0 && r.height > 0 && st.visibility !== "hidden" && st.display !== "none";
  };
  const textTypes = ["text", "email", "tel", ""];
  const userish = (i) => i.autocomplete === "username"
    || /user|login|e-?mail|conta|usu[aá]rio|account|cpf/i.test(`${i.name} ${i.id} ${i.autocomplete} ${i.placeholder}`);
  const inputs = Array.from(document.querySelectorAll("input")).filter(usable);
  // Prefere o formulário do campo em que a pessoa está (sugestões nos campos).
  const active = document.activeElement;
  const activeForm = active && active.form ? Array.from(active.form.querySelectorAll("input")).filter(usable) : [];
  const pass = (active && active.type === "password" && usable(active) ? active : null)
    || activeForm.find((i) => i.type === "password")
    || inputs.find((i) => i.type === "password") || null;
  let user = null;
  if (pass) {
    const scope = pass.form ? Array.from(pass.form.querySelectorAll("input")).filter(usable) : inputs;
    const before = scope.slice(0, scope.indexOf(pass)).filter((i) => textTypes.includes(i.type));
    user = before.slice().reverse().find(userish) || before[before.length - 1] || null;
  } else {
    user = inputs.find((i) => textTypes.includes(i.type) && userish(i)) || null;
  }
  // Escreve pelo "setter" nativo e avisa a página, para frameworks (React etc.) perceberem.
  const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value").set;
  const put = (el, value) => {
    el.focus();
    setter.call(el, value);
    el.dispatchEvent(new Event("input", { bubbles: true }));
    el.dispatchEvent(new Event("change", { bubbles: true }));
  };
  const fillUser = Boolean(user && account);
  if (fillUser) put(user, account);
  if (pass) put(pass, password);
  if (!pass && !fillUser) return { ok: false, reason: "no-field" };
  return { ok: true, user: fillUser, pass: Boolean(pass) };
}

/** Devolve à popup só os campos conhecidos, com valores conferidos. */
function sanitizeStatus(msg) {
  if (!msg || msg.type !== "status") return { state: "error" };
  if (msg.state === "host-missing" || msg.state === "timeout") {
    return { state: msg.state, detail: String(msg.detail || "").slice(0, 300) };
  }
  if (!KNOWN_STATES.has(msg.state)) return { state: "error" };
  const out = { state: msg.state };
  if (typeof msg.app === "string") out.app = msg.app.slice(0, 32);
  return out;
}

/** Só a popup desta extensão: mesmo ID, fora de qualquer aba, com URL da própria extensão. */
function isOwnPopup(sender) {
  if (!sender || sender.id !== api.runtime.id || sender.tab) return false;
  return typeof sender.url === "string" && sender.url.startsWith(api.runtime.getURL("popup.html"));
}

api.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  if (msg && isOwnInlineScript(sender)) return onInlineMessage(msg, sender, sendResponse);
  if (!isOwnPopup(sender) || !msg) return false;
  if (msg.type === "inline-sync") {
    syncInlineScript().then(() => sendResponse({ ok: true }), () => sendResponse({ ok: false }));
    return true;
  }
  if (msg.type === "state") {
    currentState().then(sendResponse, () => sendResponse({ state: "error" }));
    return true;
  }
  if (msg.type === "pair") {
    if (!pairing || pairing.phase !== "waiting") runPairing();
    sendResponse({ ok: true });
    return false;
  }
  if (msg.type === "pair-dismiss") {
    if (pairing && pairing.phase !== "waiting") pairing = null;
    sendResponse({ ok: true });
    return false;
  }
  if (msg.type === "fill" && typeof msg.id === "string") {
    activeTab().then((tab) => fillInTab(tab, msg.id)).then(sendResponse, () => sendResponse({ ok: false, reason: "error" }));
    return true;
  }
  if (msg.type === "unpair") {
    forgetPairing().then(() => { resetPort(); sendResponse({ ok: true }); }, () => sendResponse({ ok: false }));
    return true;
  }
  return false;
});

// ---------------------------------------------------------------------------
// Atalho de teclado e menu do botão direito
// ---------------------------------------------------------------------------
// Os dois contam como "a pessoa pediu", igual ao clique no ícone: o navegador
// libera a aba atual (activeTab) só por causa desse gesto. Preenchem direto
// quando há UMA credencial para o site; com várias, nenhuma ou algum
// problema, mostram a popup (Chromium) ou um aviso no ícone (Firefox só abre
// a popup no instante exato do gesto, antes da resposta do app).

const MENU_ID = "revolkov-fill";

/** Um sinal rápido no ícone, só nesta aba: texto curto, cor e a explicação no título. */
function flash(tab, text, color, title) {
  const tabId = tab && tab.id;
  if (typeof tabId !== "number") return;
  api.action.setBadgeText({ tabId, text });
  api.action.setBadgeBackgroundColor({ tabId, color });
  api.action.setTitle({ tabId, title });
  setTimeout(() => {
    api.action.setBadgeText({ tabId, text: "" });
    api.action.setTitle({ tabId, title: api.i18n.getMessage("extName") });
  }, 8000);
}

async function showPopupOrBadge(tab, items) {
  try {
    await api.action.openPopup();
  } catch (e) {
    const many = items && items.length > 1;
    flash(tab, many ? String(Math.min(items.length, 99)) : "!", many ? "#2589e6" : "#d9480f",
      api.i18n.getMessage(many ? "badgeChoose" : "badgeOpenPopup"));
  }
}

async function quickFill(tab) {
  if (!tab || !isWebPage(tab.url)) return;
  let items = null;
  try {
    const s = await currentState(tab);
    items = s.site && s.site.items;
    if (s.secure && items && items.length === 1) {
      const r = await fillInTab(tab, items[0].id);
      if (r.ok) {
        flash(tab, "\u2713", "#2e7d32", api.i18n.getMessage("fillDone", [items[0].name]));
        return;
      }
    }
  } catch (e) {
    // cai no aviso abaixo
  }
  await showPopupOrBadge(tab, items);
}

api.commands.onCommand.addListener((command, tab) => {
  if (command !== "fill-login") return;
  (tab ? Promise.resolve(tab) : activeTab()).then(quickFill);
});

api.runtime.onInstalled.addListener(() => {
  // Forma com promessa: o "browser.*" do Firefox não chama callbacks.
  Promise.resolve(api.contextMenus.removeAll()).then(() => {
    api.contextMenus.create({ id: MENU_ID, title: api.i18n.getMessage("menuFill"), contexts: ["editable"] });
  });
});

api.contextMenus.onClicked.addListener((info, tab) => {
  if (info.menuItemId !== MENU_ID || !tab) return;
  quickFill(tab);
});


// ---------------------------------------------------------------------------
// Sugestões nos campos de login (opcional; etapa 6)
// ---------------------------------------------------------------------------
// Desligado por padrão. Ligar na popup pede ao navegador a permissão de ler
// os sites (optional_host_permissions); só então o inline.js é registrado nas
// páginas. Ele mostra, ao focar um campo de login, as contas do site (nome e
// conta, num Shadow DOM fechado) e "Gerar senha forte"; e oferece salvar a
// senha quando um formulário de login é enviado. Regras:
//  - só o inline.js da própria extensão, no quadro principal (isOwnInlineScript);
//  - o site é SEMPRE o endereço que o NAVEGADOR informa (sender.url), nunca o
//    que a página ou o script dizem;
//  - preencher só aceita uma credencial que a busca ofereceu para a MESMA aba
//    e o MESMO endereço, e a senha vai direto para a página (fillInPage), não
//    para o inline.js;
//  - salvar sempre passa pelo clique da pessoa no "Salvar" (ou no "Gerar");
//    a senha capturada fica só na memória do background, até 2 minutos.

const INLINE_SCRIPT_ID = "revolkov-inline";
const PAGE_MATCHES = ["https://*/*", "http://*/*"];
const SAVE_TTL_MS = 120000;
const SAVE_TIMEOUT_MS = 15000;
const MAX_ACCOUNT = 256;
const MAX_PASSWORD = 512;

const inlineFound = new Map(); // tabId -> { url, ids: Set }
const pendingSaves = new Map(); // tabId -> { url, host, account, password, update, expires }
const generatedByTab = new Map(); // tabId -> senha gerada nesta aba (para não perguntar de novo)
const lastSubmit = new Map(); // tabId -> horário (contra enxurrada)

async function syncInlineScript() {
  let allowed = false;
  try {
    allowed = await api.permissions.contains({ origins: PAGE_MATCHES });
  } catch (e) {
    allowed = false;
  }
  let registered = [];
  try {
    registered = await api.scripting.getRegisteredContentScripts({ ids: [INLINE_SCRIPT_ID] });
  } catch (e) {
    registered = [];
  }
  if (allowed && registered.length === 0) {
    await api.scripting.registerContentScripts([{
      id: INLINE_SCRIPT_ID, js: ["inline.js"], matches: PAGE_MATCHES,
      runAt: "document_idle", allFrames: false, persistAcrossSessions: true,
    }]);
    // As abas que já estavam abertas também ganham as sugestões, sem recarregar.
    try {
      const tabs = await api.tabs.query({ url: PAGE_MATCHES });
      for (const tab of tabs) {
        Promise.resolve(api.scripting.executeScript({ target: { tabId: tab.id, frameIds: [0] }, files: ["inline.js"] })).catch(() => {});
      }
    } catch (e) {
      // sem abas ou sem acesso: ficam para a próxima carga
    }
  } else if (!allowed && registered.length > 0) {
    await api.scripting.unregisterContentScripts({ ids: [INLINE_SCRIPT_ID] });
  }
}

api.runtime.onInstalled.addListener(() => { syncInlineScript().catch(() => {}); });
if (api.runtime.onStartup) api.runtime.onStartup.addListener(() => { syncInlineScript().catch(() => {}); });
if (api.permissions.onAdded) api.permissions.onAdded.addListener(() => { syncInlineScript().catch(() => {}); });
if (api.permissions.onRemoved) api.permissions.onRemoved.addListener(() => { syncInlineScript().catch(() => {}); });

api.tabs.onRemoved.addListener((tabId) => {
  inlineFound.delete(tabId);
  pendingSaves.delete(tabId);
  generatedByTab.delete(tabId);
  lastSubmit.delete(tabId);
});

/** Só o inline.js desta extensão, no quadro principal de uma página web da aba. */
function isOwnInlineScript(sender) {
  if (!sender || sender.id !== api.runtime.id || !sender.tab || typeof sender.tab.id !== "number") return false;
  if (sender.frameId !== 0 || !isWebPage(sender.url) || !isWebPage(sender.tab.url)) return false;
  try {
    return new URL(sender.url).origin === new URL(sender.tab.url).origin;
  } catch (e) {
    return false;
  }
}

/** Sessão cifrada pronta? "ok", "not-paired", "locked", "busy" ou "error". */
async function inlineSession() {
  if (pairing && pairing.phase === "waiting") return "busy";
  const stored = await loadPairing();
  if (!stored) return "not-paired";
  const s = await ensureSession(stored);
  if (s.ok) return "ok";
  if (s.code === "unknown-pairing") {
    await forgetPairing();
    return "not-paired";
  }
  if (s.code === "locked") return "locked";
  return ["app-closed", "host-missing", "timeout", "refused"].includes(s.code) ? "app-closed" : "error";
}

/** Senha aleatória com maiúscula, minúscula, número e símbolo (sem 0/O, 1/l/I). */
function generatePassword(length = 20) {
  const sets = ["ABCDEFGHJKLMNPQRSTUVWXYZ", "abcdefghijkmnopqrstuvwxyz", "23456789", "!@#$%&*?-_=+"];
  const all = sets.join("");
  const randInt = (n) => {
    const max = Math.floor(0x100000000 / n) * n; // sem viés
    const b = new Uint32Array(1);
    for (;;) {
      crypto.getRandomValues(b);
      if (b[0] < max) return b[0] % n;
    }
  };
  const chars = sets.map((set) => set[randInt(set.length)]);
  while (chars.length < length) chars.push(all[randInt(all.length)]);
  for (let i = chars.length - 1; i > 0; i--) {
    const j = randInt(i + 1);
    [chars[i], chars[j]] = [chars[j], chars[i]];
  }
  return chars.join("");
}

/**
 * Roda DENTRO da página: escreve a senha gerada nos campos de senha do
 * formulário em que a pessoa está (os de "nova senha", se a página marcou;
 * senão todos, para pegar o "confirmar senha"). Nunca envia o formulário.
 */
function fillGeneratedInPage(expectedOrigin, password) {
  if (location.origin !== expectedOrigin) return { ok: false, reason: "origin" };
  const usable = (el) => {
    if (el.disabled || el.readOnly) return false;
    const r = el.getBoundingClientRect();
    const st = getComputedStyle(el);
    return r.width > 0 && r.height > 0 && st.visibility !== "hidden" && st.display !== "none";
  };
  const active = document.activeElement;
  const scope = (active && active.form) || document;
  const passes = Array.from(scope.querySelectorAll("input[type=password]")).filter(usable);
  const fresh = passes.filter((i) => /new-password/i.test(i.autocomplete || ""));
  const targets = fresh.length ? fresh : passes;
  const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value").set;
  for (const el of targets) {
    el.focus();
    setter.call(el, password);
    el.dispatchEvent(new Event("input", { bubbles: true }));
    el.dispatchEvent(new Event("change", { bubbles: true }));
  }
  return targets.length ? { ok: true, count: targets.length } : { ok: false, reason: "no-field" };
}

const cap = (v, n) => (typeof v === "string" ? v.slice(0, n) : "");

async function inlineFind(sender) {
  const st = await inlineSession();
  if (st !== "ok") return { state: st };
  const url = sender.url;
  const r = await sealedRequest({ type: "find", url });
  if (r.type !== "found" || !Array.isArray(r.items)) return { state: "error" };
  const items = r.items
    .filter((i) => i && typeof i.id === "string" && typeof i.name === "string")
    .slice(0, 8)
    .map((i) => ({ id: i.id.slice(0, 64), name: i.name.slice(0, 200), account: String(i.account || "").slice(0, 200) }));
  inlineFound.set(sender.tab.id, { url, ids: new Set(items.map((i) => i.id)) });
  return { state: "ok", host: cap(r.host, 253), items };
}

async function inlineFill(sender, id) {
  const found = inlineFound.get(sender.tab.id);
  if (!found || found.url !== sender.url || !found.ids.has(id)) return { ok: false, reason: "changed" };
  const r = await sealedRequest({ type: "fill", id, url: sender.url });
  if (r.type !== "credential" || typeof r.password !== "string") return { ok: false, reason: cap(r.code || "error", 40) };
  const results = await api.scripting.executeScript({
    target: { tabId: sender.tab.id, frameIds: [0] },
    func: fillInPage,
    args: [new URL(sender.url).origin, typeof r.account === "string" ? r.account : "", r.password],
  });
  const res = results && results[0] && results[0].result;
  return res && res.ok ? { ok: true } : { ok: false, reason: (res && res.reason) || "no-field" };
}

async function inlineGenerate(sender, account) {
  const st = await inlineSession();
  if (st !== "ok") return { ok: false, reason: st };
  const password = generatePassword();
  // Grava ANTES de preencher: a senha nova nunca fica só na página.
  const r = await sealedRequest({ type: "save", url: sender.url, account: cap(account, MAX_ACCOUNT), password, commit: true });
  if (r.type !== "save-result" || !["added", "updated", "same"].includes(r.result)) return { ok: false, reason: "save" };
  generatedByTab.set(sender.tab.id, password);
  const results = await api.scripting.executeScript({
    target: { tabId: sender.tab.id, frameIds: [0] },
    func: fillGeneratedInPage,
    args: [new URL(sender.url).origin, password],
  });
  const res = results && results[0] && results[0].result;
  return { ok: Boolean(res && res.ok), saved: r.result };
}

function showSaveIn(tabId, p) {
  const msg = { type: "show-save", host: p.host, account: p.account, update: p.update };
  Promise.resolve(api.tabs.sendMessage(tabId, msg, { frameId: 0 })).catch(() => {});
}

async function inlineSubmitted(sender, account, password) {
  const tabId = sender.tab.id;
  if (!password || password.length > MAX_PASSWORD || account.length > MAX_ACCOUNT) return { ok: false };
  const now = Date.now();
  if (now - (lastSubmit.get(tabId) || 0) < 2000) return { ok: false, reason: "busy" };
  lastSubmit.set(tabId, now);
  const st = await inlineSession();
  if (st !== "ok") return { ok: false, reason: st };
  if (generatedByTab.get(tabId) === password) {
    // Senha que a pessoa gerou aqui: já está no cofre; só completa a conta, sem perguntar.
    generatedByTab.delete(tabId);
    await sealedRequest({ type: "save", url: sender.url, account, password, commit: true });
    return { ok: true };
  }
  const r = await sealedRequest({ type: "save", url: sender.url, account, password, commit: false });
  if (r.type !== "save-result" || (r.result !== "new" && r.result !== "update")) return { ok: true };
  const p = { url: sender.url, host: cap(r.host, 253), account, password, update: r.result === "update", expires: now + SAVE_TTL_MS };
  pendingSaves.set(tabId, p);
  showSaveIn(tabId, p);
  return { ok: true };
}

function pendingFor(tabId) {
  const p = pendingSaves.get(tabId);
  if (p && p.expires < Date.now()) {
    pendingSaves.delete(tabId);
    return null;
  }
  return p || null;
}

async function inlineSaveAnswer(sender, save) {
  const tabId = sender.tab.id;
  const p = pendingFor(tabId);
  pendingSaves.delete(tabId);
  if (!p || !save) return { ok: true, result: "skipped" };
  const st = await inlineSession();
  if (st !== "ok") return { ok: false, reason: st };
  const r = await sealedRequest({ type: "save", url: p.url, account: p.account, password: p.password, commit: true });
  return r.type === "save-result" ? { ok: true, result: cap(r.result, 20) } : { ok: false, reason: cap(r.code || "error", 40) };
}

function onInlineMessage(msg, sender, sendResponse) {
  const reply = (promise) => {
    promise.then(sendResponse, () => sendResponse({ ok: false, state: "error" }));
    return true;
  };
  switch (msg.type) {
    case "inline-find":
      return reply(inlineFind(sender));
    case "inline-fill":
      return typeof msg.id === "string" ? reply(inlineFill(sender, msg.id)) : false;
    case "inline-generate":
      return reply(inlineGenerate(sender, cap(msg.account, MAX_ACCOUNT)));
    case "inline-submitted":
      return reply(inlineSubmitted(sender, cap(msg.account, MAX_ACCOUNT).trim(), typeof msg.password === "string" ? msg.password : ""));
    case "inline-hello": {
      const p = pendingFor(sender.tab.id);
      sendResponse(p ? { save: { host: p.host, account: p.account, update: p.update } } : {});
      return false;
    }
    case "inline-save-answer":
      return reply(inlineSaveAnswer(sender, msg.save === true));
    default:
      return false;
  }
}
