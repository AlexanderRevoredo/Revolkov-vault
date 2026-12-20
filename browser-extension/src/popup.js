// Popup da extensão: pergunta ao background o estado (app, pareamento,
// sessão segura) e mostra. Só textContent, nunca HTML montado em texto:
// nada vindo de fora vira marcação.
"use strict";

const api = globalThis.browser ?? globalThis.chrome;
const t = (key, subs) => api.i18n.getMessage(key, subs) || key;
const $ = (id) => document.getElementById(id);

const PLAIN = {
  checking: ["stateChecking", ""],
  locked: ["stateLocked", "hintLocked"],
  "app-closed": ["stateAppClosed", "hintAppClosed"],
  refused: ["stateRefused", "hintRefused"],
  "host-missing": ["stateHostMissing", "hintHostMissing"],
  timeout: ["stateTimeout", "hintTimeout"],
  error: ["stateError", "hintError"],
};

const PAIR_ERRORS = {
  refused: "pairErrRefused",
  timeout: "pairErrTimeout",
  busy: "pairErrBusy",
  locked: "pairErrLocked",
  "too-many": "pairErrTooMany",
  "commit-mismatch": "pairErrProof",
  "bad-proof": "pairErrProof",
};

let pollTimer = null;

function render({ dot, title, hint = "", detail = "", sas = "", primary = "", unpair = false, retry = true }) {
  $("status").dataset.state = dot;
  $("title").textContent = title;
  $("hint").textContent = hint;
  $("detail").textContent = detail;
  $("detail").hidden = !detail;
  $("sas").textContent = sas ? `${sas.slice(0, 3)} ${sas.slice(3)}` : "";
  $("sas").hidden = !sas;
  $("primary").textContent = primary ? t(primary) : "";
  $("primary").hidden = !primary;
  $("primary").dataset.action = primary;
  $("unpair").hidden = !unpair;
  $("retry").hidden = !retry;
  $("retry").disabled = dot === "checking";
  renderLogins([]);
  $("tip").hidden = true;
}

const FILL_ERRORS = {
  changed: "fillErrChanged",
  "no-field": "fillErrNoField",
  origin: "fillErrChanged",
  "not-found": "fillErrNotFound",
  locked: "pairErrLocked",
};

/** Mostra o atalho de verdade (a pessoa pode ter trocado em chrome://extensions/shortcuts). */
async function showShortcutTip() {
  try {
    const all = await api.commands.getAll();
    const cmd = all.find((c) => c.name === "fill-login");
    if (cmd && cmd.shortcut) {
      $("tip").textContent = t("tipShortcut", [cmd.shortcut]);
      $("tip").hidden = false;
    }
  } catch (e) {
    // sem atalho configurado: sem dica
  }
}

/** Uma linha por credencial: nome e conta. Clicar preenche a aba (a senha nunca aparece aqui). */
function renderLogins(items) {
  const list = $("logins");
  list.replaceChildren();
  list.hidden = items.length === 0;
  for (const item of items) {
    const li = document.createElement("li");
    const b = document.createElement("button");
    b.type = "button";
    b.className = "login";
    const name = document.createElement("span");
    name.className = "login-name";
    name.textContent = item.name;
    const account = document.createElement("span");
    account.className = "login-account";
    account.textContent = item.account;
    b.append(name, account);
    b.title = t("fillTitle", [item.name]);
    b.addEventListener("click", () => fill(item, b));
    li.append(b);
    list.append(li);
  }
}

async function fill(item, button) {
  for (const b of document.querySelectorAll("button.login")) b.disabled = true;
  const r = await send({ type: "fill", id: item.id });
  if (r && r.ok) {
    $("hint").textContent = t(r.pass ? "fillDone" : "fillDoneUserOnly", [item.name]);
    setTimeout(() => window.close(), 700);
    return;
  }
  for (const b of document.querySelectorAll("button.login")) b.disabled = false;
  $("hint").textContent = t(FILL_ERRORS[r && r.reason] || "fillErrOther");
  button.focus();
}

// Sugestões nos campos: liga pedindo ao navegador a permissão de ler os sites
// (precisa ser chamada direto no clique). O background registra o script.
const PAGE_MATCHES = ["https://*/*", "http://*/*"];

async function showInlineToggle(paired) {
  $("inline").hidden = !paired;
  if (!paired) return;
  try {
    $("inline-check").checked = await api.permissions.contains({ origins: PAGE_MATCHES });
  } catch (e) {
    $("inline").hidden = true;
  }
}

$("inline-check").addEventListener("change", (e) => {
  const want = e.target.checked;
  const ask = want ? api.permissions.request({ origins: PAGE_MATCHES }) : api.permissions.remove({ origins: PAGE_MATCHES });
  Promise.resolve(ask).then(
    (ok) => {
      if (!ok) e.target.checked = !want;
      send({ type: "inline-sync" });
    },
    () => { e.target.checked = !want; },
  );
});

function show(s) {
  clearTimeout(pollTimer);
  showInlineToggle(Boolean(s.paired));
  const p = s.pairing;
  if (p && p.phase === "waiting") {
    pollTimer = setTimeout(refresh, 1000);
    return render({ dot: "awaiting", title: t("pairWaitTitle"), sas: p.sas,
      hint: p.sas ? t("pairWaitHint") : t("stateChecking"), retry: false });
  }
  if (p && p.phase === "error") {
    return render({ dot: "error", title: t("pairErrTitle"), hint: t(PAIR_ERRORS[p.code] || "pairErrOther"), primary: "pairAgain" });
  }
  if (s.state === "unlocked") {
    if (s.secure) {
      const site = s.site || {};
      let hint = t("hintPaired");
      if (site.noSite) hint = t("hintNoSite");
      else if (site.error) hint = t("hintFindError");
      else if (site.items && site.items.length === 0) hint = t("hintNoLogins", [site.host || ""]);
      else if (site.items) hint = t("hintPickLogin", [site.host || ""]);
      render({ dot: "unlocked", title: t("stateUnlocked"), hint,
        detail: s.app ? t("appVersion", [s.app]) : "", unpair: true });
      if (site.items && site.items.length) showShortcutTip();
      return renderLogins(site.items || []);
    }
    if (s.paired) {
      return render({ dot: "error", title: t("stateSessionError"), hint: t("hintSessionError"), unpair: true });
    }
    return render({ dot: "unlocked", title: t("stateUnlocked"),
      hint: t(s.revoked ? "hintRevoked" : "hintNotPaired"), primary: "pairButton" });
  }
  const [titleKey, hintKey] = PLAIN[s.state] || PLAIN.error;
  const detail = s.detail || (s.app ? t("appVersion", [s.app]) : "");
  return render({ dot: PLAIN[s.state] ? s.state : "error", title: t(titleKey), hint: hintKey ? t(hintKey) : "",
    detail: s.paired ? [t("pairedNote"), detail].filter(Boolean).join(" · ") : detail });
}

async function send(msg) {
  try {
    return (await api.runtime.sendMessage(msg)) || { state: "error" };
  } catch (e) {
    return { state: "error" };
  }
}

async function refresh() {
  if ($("status").dataset.state !== "awaiting") render({ dot: "checking", title: t("stateChecking") });
  show(await send({ type: "state" }));
}

$("primary").addEventListener("click", async () => {
  if ($("primary").dataset.action === "pairAgain") await send({ type: "pair-dismiss" });
  await send({ type: "pair" });
  refresh();
});
$("unpair").addEventListener("click", async () => {
  await send({ type: "unpair" });
  refresh();
});
$("retry").addEventListener("click", async () => {
  await send({ type: "pair-dismiss" });
  refresh();
});

document.documentElement.lang = api.i18n.getUILanguage();
$("retry").textContent = t("retry");
$("unpair").textContent = t("unpairButton");
$("inline-title").textContent = t("popInlineToggle");
$("inline-hint").textContent = t("popInlineHint");
refresh();
