// REVOLKOV VAULT — as contas do pareamento e do canal cifrado, iguais às do
// app (BridgeCrypto.java). Só WebCrypto: ECDH P-256, HKDF-SHA256,
// HMAC-SHA256, AES-256-GCM. As chaves que ficam guardadas são importadas
// como NÃO extraíveis: nem o próprio código da extensão consegue lê-las de
// volta como bytes.
"use strict";

const RevolkovCrypto = (() => {
  const subtle = globalThis.crypto.subtle;
  const enc = new TextEncoder();
  const NONCE_BYTES = 16;
  const DIR_E2A = 1;
  const DIR_A2E = 2;

  const ascii = (s) => enc.encode(s);

  function concat(...parts) {
    const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
    let i = 0;
    for (const p of parts) { out.set(p, i); i += p.length; }
    return out;
  }

  function random(n) {
    return globalThis.crypto.getRandomValues(new Uint8Array(n));
  }

  function b64(bytes) {
    let s = "";
    for (const b of bytes) s += String.fromCharCode(b);
    return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
  }

  function unb64(text, expectedLength = -1) {
    if (typeof text !== "string" || !/^[A-Za-z0-9_-]*$/.test(text)) throw new Error("base64 inválido");
    const s = atob(text.replace(/-/g, "+").replace(/_/g, "/") + "===".slice((text.length + 3) % 4));
    const out = Uint8Array.from(s, (c) => c.charCodeAt(0));
    if (expectedLength >= 0 && out.length !== expectedLength) throw new Error("tamanho inesperado");
    return out;
  }

  async function sha256(data) {
    return new Uint8Array(await subtle.digest("SHA-256", data));
  }

  async function hkdfBytes(ikm, salt, info, length) {
    const key = await subtle.importKey("raw", ikm, "HKDF", false, ["deriveBits"]);
    return hkdfWithKey(key, salt, info, length);
  }

  async function hkdfWithKey(key, salt, info, length) {
    return new Uint8Array(await subtle.deriveBits({ name: "HKDF", hash: "SHA-256", salt, info }, key, length * 8));
  }

  async function hmacBytes(keyBytes, data) {
    const key = await subtle.importKey("raw", keyBytes, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
    return new Uint8Array(await subtle.sign("HMAC", key, data));
  }

  // --- ECDH ---

  async function newKeyPair() {
    const pair = await subtle.generateKey({ name: "ECDH", namedCurve: "P-256" }, false, ["deriveBits"]);
    const pub = new Uint8Array(await subtle.exportKey("raw", pair.publicKey));
    return { privateKey: pair.privateKey, pub };
  }

  async function ecdh(privateKey, theirRaw) {
    if (theirRaw.length !== 65 || theirRaw[0] !== 4) throw new Error("chave pública inválida");
    // importKey recusa ponto fora da curva.
    const theirs = await subtle.importKey("raw", theirRaw, { name: "ECDH", namedCurve: "P-256" }, false, []);
    return new Uint8Array(await subtle.deriveBits({ name: "ECDH", public: theirs }, privateKey, 256));
  }

  // --- pareamento ---

  const commitment = (pubE, nE) => sha256(concat(ascii("revolkov-commit-v1"), pubE, nE));
  const transcript = (pubE, pubA, nE, nA) => concat(ascii("revolkov-pair-v1"), pubE, pubA, nE, nA);

  const pairingKeyBytes = (z, pubE, pubA, nE, nA) =>
    hkdfBytes(z, concat(nE, nA), transcript(pubE, pubA, nE, nA), 32);

  async function sas(z, pubE, pubA, nE, nA) {
    const b = await hkdfBytes(z, concat(nE, nA), concat(transcript(pubE, pubA, nE, nA), ascii("sas")), 4);
    const v = ((b[0] << 24) >>> 0) + (b[1] << 16) + (b[2] << 8) + b[3];
    return String(v % 1000000).padStart(6, "0");
  }

  /** A chave de pareamento vira duas chaves NÃO extraíveis: uma para HKDF, outra para HMAC. */
  async function importPairingKey(keyBytes) {
    const hkdf = await subtle.importKey("raw", keyBytes, "HKDF", false, ["deriveBits"]);
    const hmac = await subtle.importKey("raw", keyBytes, { name: "HMAC", hash: "SHA-256" }, false, ["sign", "verify"]);
    return { hkdf, hmac };
  }

  /** Confere uma prova HMAC em tempo constante (verify do próprio WebCrypto). */
  const verify = (keys, proof, data) => subtle.verify("HMAC", keys.hmac, proof, data);

  const pairedProofOk = (keys, pairingId, proof) =>
    verify(keys, proof, concat(ascii("revolkov-paired-v1"), ascii(pairingId)));

  const acceptProofOk = (keys, pairingId, nE, nA, proof) =>
    verify(keys, proof, concat(ascii("revolkov-accept-v1"), ascii(pairingId), nE, nA));

  // --- sessão ---

  const sessionKeyBytes = (keys, pairingId, nE, nA) =>
    hkdfWithKey(keys.hkdf, concat(nE, nA), concat(ascii("revolkov-session-v1"), ascii(pairingId)), 64);

  async function sessionKeys(keys, pairingId, nE, nA) {
    const okm = await sessionKeyBytes(keys, pairingId, nE, nA);
    const imp = (b) => subtle.importKey("raw", b, "AES-GCM", false, ["encrypt", "decrypt"]);
    const out = { e2a: await imp(okm.slice(0, 32)), a2e: await imp(okm.slice(32, 64)) };
    okm.fill(0);
    return out;
  }

  function seqBytes(seq) {
    const b = new Uint8Array(8);
    new DataView(b.buffer).setBigUint64(0, BigInt(seq));
    return b;
  }

  const iv = (dir, seq) => concat(new Uint8Array([dir, 0, 0, 0]), seqBytes(seq));
  const aad = (dir, seq) => concat(ascii("revolkov-sealed-v1"), new Uint8Array([dir]), seqBytes(seq));

  async function seal(key, dir, seq, plaintext) {
    return new Uint8Array(await subtle.encrypt({ name: "AES-GCM", iv: iv(dir, seq), additionalData: aad(dir, seq) }, key, plaintext));
  }

  async function open(key, dir, seq, sealed) {
    return new Uint8Array(await subtle.decrypt({ name: "AES-GCM", iv: iv(dir, seq), additionalData: aad(dir, seq) }, key, sealed));
  }

  /** Os mesmos valores fixos do BridgeCryptoTest (Java), para conferir que os dois lados fazem a mesma conta. */
  async function crossCheck() {
    const hex = (b) => Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");
    const fill = (n, v) => new Uint8Array(n).fill(v);
    const z = fill(32, 0x11), pe = concat(new Uint8Array([4]), fill(64, 0x22)), pa = concat(new Uint8Array([4]), fill(64, 0x33));
    const ne = fill(16, 0x44), na = fill(16, 0x55);
    const key = await pairingKeyBytes(z, pe, pa, ne, na);
    const keys = await importPairingKey(key);
    const sk = await sessionKeyBytes(keys, "pairing-id-0001", ne, na);
    const e2a = await subtle.importKey("raw", sk.slice(0, 32), "AES-GCM", false, ["encrypt"]);
    return {
      PAIRING_KEY: hex(key),
      SAS: await sas(z, pe, pa, ne, na),
      COMMIT: hex(await commitment(pe, ne)),
      PAIRED_PROOF: hex(await hmacBytes(key, concat(ascii("revolkov-paired-v1"), ascii("pairing-id-0001")))),
      ACCEPT_PROOF: hex(await hmacBytes(key, concat(ascii("revolkov-accept-v1"), ascii("pairing-id-0001"), ne, na))),
      K_E2A: hex(sk.slice(0, 32)),
      K_A2E: hex(sk.slice(32, 64)),
      SEALED: hex(await seal(e2a, DIR_E2A, 1, ascii('{"type":"status"}'))),
    };
  }

  return {
    NONCE_BYTES, DIR_E2A, DIR_A2E, random, b64, unb64, ascii,
    newKeyPair, ecdh, commitment, pairingKeyBytes, sas, importPairingKey,
    pairedProofOk, acceptProofOk, sessionKeys, seal, open, crossCheck,
  };
})();
