// REVOLKOV VAULT — sugestões nos campos de login (etapa 6, opcional).
//
// Só roda quando a pessoa liga "Sugerir nos campos de login" na popup (o
// background registra este arquivo depois que o navegador concede a
// permissão). Regras:
//  - só no quadro principal; nunca lê nem guarda senha do cofre: o
//    preenchimento é feito pelo background direto na página;
//  - a lista fica num Shadow DOM FECHADO (a página não lê os nomes e contas)
//    e só aceita cliques e teclas de verdade (event.isTrusted), então a
//    página não consegue "clicar" numa credencial sozinha;
//  - texto só por textContent (nunca HTML montado a partir de texto);
//  - o site quem decide é o background, pelo endereço que o navegador informa.
"use strict";

(() => {
  if (window.top !== window || globalThis.__revolkovVaultInline) return;
  globalThis.__revolkovVaultInline = true;

  const api = globalThis.browser ?? globalThis.chrome;
  const t = (key, subs) => api.i18n.getMessage(key, subs) || key;
  const send = (msg) => Promise.resolve(api.runtime.sendMessage(msg)).catch(() => null);

  const USERISH = /user|login|e-?mail|conta|usu[aá]rio|account|cpf|phone|celular|identifier/i;
  const SUBMITISH = /entrar|login|log in|sign in|signin|acessar|continuar|continue|next|pr[oó]ximo|cadastr|sign up|signup|registr|criar|create|enviar|submit|salvar|save/i;
  const TEXT_TYPES = ["text", "email", "tel"];
  const CACHE_MS = 30000;

  let disabled = false; // não pareada: esta página não pergunta mais
  let cache = null; // { at, data }
  let field = null; // campo com a lista aberta
  let activeIndex = -1;
  let menuItems = []; // { el, run }

  // -------------------------------------------------------------------------
  // Campos
  // -------------------------------------------------------------------------

  const isInput = (el) => el instanceof HTMLInputElement;
  const isPassword = (el) => isInput(el) && el.type === "password";
  const isTextish = (el) => isInput(el) && TEXT_TYPES.includes(el.type);

  function usable(el) {
    if (!isInput(el) || el.disabled || el.readOnly) return false;
    const r = el.getBoundingClientRect();
    const st = getComputedStyle(el);
    return r.width > 0 && r.height > 0 && st.visibility !== "hidden" && st.display !== "none";
  }

  function passwordsNear(el) {
    const scope = (el && el.form) || document;
    return Array.from(scope.querySelectorAll("input[type=password]")).filter(usable);
  }

  function describes(el) {
    return `${el.name} ${el.id} ${el.autocomplete || ""} ${el.placeholder || ""} ${el.getAttribute("aria-label") || ""}`;
  }

  function isLoginField(el) {
    if (!usable(el)) return false;
    if (isPassword(el)) return !/one-time-code|cc-/i.test(el.autocomplete || "");
    if (!isTextish(el)) return false;
    if (/one-time-code|cc-|search/i.test(`${el.autocomplete || ""} ${el.type}`)) return false;
    return /username|email/i.test(el.autocomplete || "") || el.type === "email" || USERISH.test(describes(el));
  }

  /** A conta digitada no formulário: o campo de texto antes da primeira senha. */
  function accountNear(el) {
    const scope = (el && el.form) || document;
    const inputs = Array.from(scope.querySelectorAll("input")).filter(usable);
    const firstPass = inputs.findIndex(isPassword);
    const before = (firstPass >= 0 ? inputs.slice(0, firstPass) : inputs).filter(isTextish);
    const user = before.slice().reverse().find((i) => USERISH.test(describes(i)) || i.type === "email")
      || before[before.length - 1];
    return user ? String(user.value || "").trim().slice(0, 256) : "";
  }

  /** Página de cadastro ou de troca de senha? (oferece gerar senha mesmo havendo contas) */
  function looksLikeNewPassword(el) {
    const passes = passwordsNear(el);
    return passes.length >= 2 || passes.some((p) => /new-password/i.test(p.autocomplete || ""));
  }

  // -------------------------------------------------------------------------
  // Aparência (Shadow DOM fechado)
  // -------------------------------------------------------------------------

  const CSS = `
    :host { all: initial; }
    * { box-sizing: border-box; font-family: system-ui, -apple-system, "Segoe UI", Roboto, Ubuntu, sans-serif; }
    .card { background: var(--bg); color: var(--fg); border: 1px solid var(--line); border-radius: 12px;
      box-shadow: 0 10px 28px rgba(0,0,0,.28); overflow: hidden; font-size: 13px; line-height: 1.3; }
    .head { display: flex; align-items: center; gap: 6px; padding: 8px 12px 6px; color: var(--muted);
      font-size: 11px; font-weight: 600; letter-spacing: .02em; }
    .head .shield { width: 12px; height: 12px; border-radius: 3px; background: var(--accent); }
    button.item { all: unset; display: flex; align-items: center; gap: 10px; width: 100%; padding: 8px 12px;
      cursor: pointer; box-sizing: border-box; }
    button.item.active, button.item:hover { background: var(--hover); }
    .mono { flex: none; width: 30px; height: 30px; border-radius: 9px; display: grid; place-items: center;
      background: var(--mono-l-bg, var(--mono)); color: var(--mono-l-ink, var(--mono-ink)); font-weight: 700; font-size: 12px; }
    @media (prefers-color-scheme: dark) {
      .mono { background: var(--mono-d-bg, var(--mono)); color: var(--mono-d-ink, var(--mono-ink)); }
    }
    .mono.gen { background: var(--accent-soft); color: var(--accent); font-size: 16px; }
    .text { display: flex; flex-direction: column; min-width: 0; }
    .name { font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
    .sub { color: var(--muted); font-size: 12px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
    .note { padding: 8px 12px 10px; color: var(--muted); }
    .sep { height: 1px; background: var(--line); margin: 2px 0; }
    .bar { width: 340px; padding: 14px 16px; }
    .bar .title { font-weight: 700; font-size: 14px; margin: 2px 0 4px; }
    .bar .sub { white-space: normal; }
    .row { display: flex; justify-content: flex-end; gap: 8px; margin-top: 12px; }
    button.btn { all: unset; cursor: pointer; padding: 7px 14px; border-radius: 16px; font-weight: 600; font-size: 13px; }
    button.btn.primary { background: var(--accent); color: var(--on-accent); }
    button.btn.ghost { color: var(--accent); }
    .toast { padding: 10px 14px; }
    .card { --bg: #ffffff; --fg: #1a2130; --muted: #5f6b7c; --line: #dfe3ea; --hover: #e6f1fc;
      --accent: #0f6ab4; --accent-soft: #dceeff; --on-accent: #ffffff; --mono: rgba(91,107,134,.14); --mono-ink: #4a5a72; }
    @media (prefers-color-scheme: dark) {
      .card { --bg: #1a2130; --fg: #e6ebf2; --muted: #98a3b5; --line: #323c4e; --hover: #1d3a5a;
        --accent: #52b4ff; --accent-soft: #173b5c; --on-accent: #00213a; --mono: rgba(152,163,181,.20); --mono-ink: #c3cede; }
    }
  `;

  function layer(name) {
    const host = document.createElement(name);
    host.style.cssText = "all: initial; position: fixed; z-index: 2147483647; top: 0; left: 0;";
    const root = host.attachShadow({ mode: "closed" });
    const style = document.createElement("style");
    style.textContent = CSS;
    root.append(style);
    return { host, root };
  }

  function el(tag, cls, text) {
    const e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text !== undefined) e.textContent = text;
    return e;
  }

  function header() {
    const h = el("div", "head");
    h.append(el("span", "shield"), el("span", "", "REVOLKOV VAULT"));
    return h;
  }

  /** Clique de verdade da pessoa (a página não consegue fabricar um isTrusted). */
  function onRealClick(button, run) {
    button.addEventListener("mousedown", (e) => e.preventDefault()); // o campo continua focado
    button.addEventListener("click", (e) => {
      if (!e.isTrusted) return;
      e.preventDefault();
      e.stopPropagation();
      run();
    });
  }

  // -------------------------------------------------------------------------
  // A lista embaixo do campo
  // -------------------------------------------------------------------------

  let menu = null; // { host, root, card }

  function hideMenu() {
    if (menu) menu.host.remove();
    menu = null;
    field = null;
    menuItems = [];
    activeIndex = -1;
  }

  function place() {
    if (!menu || !field) return;
    const r = field.getBoundingClientRect();
    if (r.width === 0 && r.height === 0) return hideMenu();
    const width = Math.max(Math.min(r.width, 380), 260);
    const left = Math.min(Math.max(8, r.left), window.innerWidth - width - 8);
    const height = menu.card.offsetHeight || 120;
    const below = r.bottom + 4 + height <= window.innerHeight || r.top - 4 - height < 0;
    menu.card.style.width = `${width}px`;
    menu.host.style.left = `${left}px`;
    menu.host.style.top = `${below ? r.bottom + 4 : r.top - 4 - height}px`;
  }

  function addItem(card, { mono, monoClass, monoStyle, name, sub, run }) {
    const b = el("button", "item");
    b.type = "button";
    const m = el("span", `mono ${monoClass || ""}`, mono);
    if (monoStyle) m.style.cssText = monoStyle;
    const text = el("span", "text");
    text.append(el("span", "name", name));
    if (sub) text.append(el("span", "sub", sub));
    b.append(m, text);
    onRealClick(b, run);
    menuItems.push({ el: b, run });
    card.append(b);
  }

  // Selo igual ao do app (service/Monogram.java): mesmas iniciais e mesma cor por nome.
  const PALETTE = ["#2f5fa8", "#6a4bb0", "#1f6f66", "#9a4a24", "#9b3a6c", "#3d6b38", "#4a5a78", "#7a5a12"];
  const normalize = (s) => String(s || "").normalize("NFD").replace(/\p{M}/gu, "");
  const words = (s) => normalize(s).split(/[^\p{L}\p{N}]+/u).filter(Boolean);

  function initials(name) {
    const w = words(name);
    if (!w.length) return "?";
    if (w.length >= 2) return (w[0][0] + w[1][0]).toUpperCase();
    const word = w[0];
    if (word.length >= 2 && word.length <= 3 && word === word.toUpperCase()) return word;
    if (word.length === 1) return word.toUpperCase();
    const lower = word.toLowerCase();
    for (let i = 1; i < lower.length; i++) {
      const c = lower[i];
      if (/\p{L}/u.test(c) && !"aeiouy".includes(c)) return (lower[0] + c).toUpperCase();
    }
    return lower.slice(0, 2).toUpperCase();
  }

  /** As mesmas cores do selo no app: fundo translúcido e letra clareada (escuro) ou escurecida (claro). */
  function monogramStyle(name) {
    const key = normalize(name).toLowerCase().trim();
    let h = 0;
    for (let i = 0; i < key.length; i++) h = (Math.imul(31, h) + key.charCodeAt(i)) | 0; // String.hashCode do Java
    const hex = PALETTE[((h % PALETTE.length) + PALETTE.length) % PALETTE.length];
    const rgb = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16));
    const mix = (to, f) => rgb.map((c) => Math.round(c + (to - c) * f)).join(", ");
    return `--mono-d-bg: rgba(${rgb.join(", ")}, 0.24); --mono-d-ink: rgb(${mix(255, 0.5)});`
      + ` --mono-l-bg: rgba(${rgb.join(", ")}, 0.15); --mono-l-ink: rgb(${mix(0, 0.2)});`;
  }

  const STATE_NOTES = { locked: "inlineLocked", "app-closed": "inlineAppClosed", error: "inlineError", busy: "inlineError" };
  let noteShown = false; // aviso de problema: uma vez por página, para não incomodar

  function showMenu(target, data) {
    hideMenu();
    const hasPasswordField = passwordsNear(target).length > 0;
    // Gerar: no campo de senha (sem conta salva, ou em cadastro/troca de senha) e também no
    // usuário/e-mail de um formulário com senha quando o site não tem conta nenhuma.
    const wantsGenerate = data.state === "ok" && hasPasswordField
      && (isPassword(target) ? data.items.length === 0 || looksLikeNewPassword(target) : data.items.length === 0);
    const noteKey = data.state !== "ok" && hasPasswordField && !noteShown ? STATE_NOTES[data.state] : null;
    if (!data.items.length && !wantsGenerate && !noteKey) return;
    if (noteKey) noteShown = true;

    menu = layer("revolkov-vault-menu");
    field = target;
    const card = el("div", "card");
    menu.card = card;
    card.append(header());
    if (noteKey) {
      card.append(el("div", "note", t(noteKey)));
    } else {
      for (const item of data.items) {
        addItem(card, {
          mono: initials(item.name), monoStyle: monogramStyle(item.name), name: item.name, sub: item.account || t("inlineNoAccount"),
          run: () => fillWith(item),
        });
      }
      if (wantsGenerate) {
        if (data.items.length) card.append(el("div", "sep"));
        addItem(card, {
          mono: "✱", monoClass: "gen", name: t("inlineGenerate"), sub: t("inlineGenerateSub"),
          run: () => generateFor(target),
        });
      }
    }
    menu.root.append(card);
    document.documentElement.append(menu.host);
    place();
  }

  function setActive(i) {
    menuItems.forEach((m, k) => m.el.classList.toggle("active", k === i));
    activeIndex = i;
  }

  async function lookup() {
    if (cache && Date.now() - cache.at < CACHE_MS) return cache.data;
    const r = await send({ type: "inline-find" });
    const data = r && r.state ? { state: r.state, items: Array.isArray(r.items) ? r.items : [] } : { state: "error", items: [] };
    if (data.state === "not-paired") disabled = true;
    if (data.state === "ok" || data.state === "locked") cache = { at: Date.now(), data };
    return data;
  }

  async function onFocus(target) {
    if (disabled || !isLoginField(target)) return;
    if (field === target && menu) return;
    const data = await lookup();
    if (focused() !== target) return; // a pessoa já saiu do campo
    if (data.state === "not-paired") return;
    showMenu(target, data);
  }

  async function fillWith(item) {
    hideMenu();
    const r = await send({ type: "inline-fill", id: item.id });
    if (!r || !r.ok) toast(t("inlineFailed"));
  }

  async function generateFor(target) {
    const account = accountNear(target);
    hideMenu();
    const r = await send({ type: "inline-generate", account });
    cache = null;
    toast(r && r.ok ? t("inlineGenerated") : t("inlineFailed"));
  }

  /** O campo de verdade, mesmo dentro de um Shadow DOM aberto do site. */
  const realTarget = (e) => (e.composedPath && e.composedPath()[0]) || e.target;
  const focused = () => {
    let a = document.activeElement;
    while (a && a.shadowRoot && a.shadowRoot.activeElement) a = a.shadowRoot.activeElement;
    return a;
  };

  document.addEventListener("focusin", (e) => { onFocus(realTarget(e)); }, true);
  document.addEventListener("click", (e) => {
    const t = realTarget(e);
    if (e.isTrusted && isInput(t) && t === focused() && !menu) onFocus(t);
  }, true);
  document.addEventListener("focusout", (e) => {
    if (realTarget(e) === field) setTimeout(() => { if (focused() !== field) hideMenu(); }, 150);
  }, true);
  document.addEventListener("keydown", (e) => {
    if (!menu || realTarget(e) !== field || !e.isTrusted) return;
    if (e.key === "Escape") {
      hideMenu();
    } else if (e.key === "ArrowDown" && menuItems.length) {
      e.preventDefault();
      setActive((activeIndex + 1) % menuItems.length);
    } else if (e.key === "ArrowUp" && menuItems.length) {
      e.preventDefault();
      setActive((activeIndex - 1 + menuItems.length) % menuItems.length);
    } else if (e.key === "Enter") {
      if (activeIndex >= 0) {
        e.preventDefault();
        e.stopPropagation();
        menuItems[activeIndex].run();
      } else {
        hideMenu(); // Enter normal: o login segue (e a captura abaixo vê o envio)
      }
    }
  }, true);
  document.addEventListener("input", (e) => {
    if (menu && realTarget(e) === field && isPassword(field)) hideMenu(); // digitando a senha: a lista sai da frente
  }, true);
  window.addEventListener("scroll", place, true);
  window.addEventListener("resize", place);

  // -------------------------------------------------------------------------
  // Formulário enviado: oferecer salvar
  // -------------------------------------------------------------------------

  let lastCaptured = { password: "", at: 0 };

  function capture(scopeEl) {
    const passes = passwordsNear(scopeEl).filter((p) => p.value);
    if (!passes.length) return;
    const fresh = passes.filter((p) => /new-password/i.test(p.autocomplete || ""));
    const password = (fresh[0] || passes[passes.length - 1]).value;
    if (!password || password.length > 512) return;
    if (lastCaptured.password === password && Date.now() - lastCaptured.at < 5000) return;
    lastCaptured = { password, at: Date.now() };
    send({ type: "inline-submitted", account: accountNear(passes[0]), password });
  }

  document.addEventListener("submit", (e) => {
    if (e.isTrusted && e.target instanceof HTMLFormElement) capture(e.target.querySelector("input") || e.target);
  }, true);
  document.addEventListener("click", (e) => {
    if (!e.isTrusted || disabled) return;
    const b = e.target instanceof Element ? e.target.closest("button, input[type=submit], [role=button]") : null;
    if (!b) return;
    const isSubmit = (b.type === "submit" && b.form) || SUBMITISH.test(`${b.textContent || ""} ${b.value || ""} ${b.getAttribute("aria-label") || ""}`);
    if (!isSubmit) return;
    const anchor = b.form ? b.form.querySelector("input") : b;
    if (passwordsNear(anchor || b).some((p) => p.value)) capture(anchor || b);
  }, true);
  document.addEventListener("keydown", (e) => {
    const t = realTarget(e);
    if (e.isTrusted && e.key === "Enter" && isPassword(t) && !menu) capture(t);
  }, true);

  // -------------------------------------------------------------------------
  // Barra "Salvar no REVOLKOV VAULT?" e avisos curtos
  // -------------------------------------------------------------------------

  let bar = null;

  function showSaveBar(info) {
    if (bar) bar.host.remove();
    bar = layer("revolkov-vault-save");
    bar.host.style.top = "16px";
    bar.host.style.left = "auto";
    bar.host.style.right = "16px";
    const card = el("div", "card bar");
    card.append(header());
    card.append(el("div", "title", t(info.update ? "inlineUpdateTitle" : "inlineSaveTitle")));
    card.append(el("div", "sub", info.account ? `${info.host} · ${info.account}` : info.host));
    const row = el("div", "row");
    const later = el("button", "btn ghost", t("inlineNotNow"));
    const save = el("button", "btn primary", t(info.update ? "inlineUpdateButton" : "inlineSaveButton"));
    onRealClick(later, () => answer(false));
    onRealClick(save, () => answer(true));
    row.append(later, save);
    card.append(row);
    bar.root.append(card);
    document.documentElement.append(bar.host);
  }

  async function answer(save) {
    if (bar) bar.host.remove();
    bar = null;
    const r = await send({ type: "inline-save-answer", save });
    cache = null;
    if (save) toast(r && r.ok ? t("inlineSaved") : t("inlineFailed"));
  }

  function toast(text) {
    const tl = layer("revolkov-vault-toast");
    tl.host.style.top = "auto";
    tl.host.style.left = "auto";
    tl.host.style.right = "16px";
    tl.host.style.bottom = "16px";
    const card = el("div", "card toast", text);
    tl.root.append(card);
    document.documentElement.append(tl.host);
    setTimeout(() => tl.host.remove(), 3500);
  }

  api.runtime.onMessage.addListener((msg, sender) => {
    // Só o background desta extensão (sem aba): a página não fala com este canal.
    if (!sender || sender.id !== api.runtime.id || sender.tab || !msg) return;
    if (msg.type === "show-save" && typeof msg.host === "string") {
      showSaveBar({ host: msg.host.slice(0, 253), account: String(msg.account || "").slice(0, 256), update: Boolean(msg.update) });
    }
  });

  // Campo já focado quando o script chegou (autofocus da página): sugere do mesmo jeito.
  if (focused()) onFocus(focused());

  // Página nova depois de um login: se ficou um "Salvar?" pendente nesta aba, mostra.
  send({ type: "inline-hello" }).then((r) => {
    if (r && r.save && typeof r.save.host === "string") showSaveBar(r.save);
  });
})();
