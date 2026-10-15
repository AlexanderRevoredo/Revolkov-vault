package com.revolkov.vault.service;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.spec.InvalidKeySpecException;
import java.util.Base64;

/**
 * Classe LEGADA, mantida apenas para quem está vindo de uma versão bem antiga
 * do app.
 *
 * Antigamente, o arquivo master.key guardava um hash PBKDF2 da senha mestre, e
 * era ele que autorizava revelar as credenciais. Hoje quem faz esse papel é o
 * próprio cofre criptografado: se a chave derivada da senha digitada não abrir
 * o vault.dat, a senha está errada — ver PasswordStorage.unlock() e
 * PasswordStorage.matchesPassword().
 *
 * Por que o master.key foi aposentado:
 *
 * 1. Era um SEGUNDO alvo para ataque offline. Quem copiasse a pasta poderia
 *    atacar o hash dele em vez do cofre — e descobrir a senha por ali abre o
 *    cofre do mesmo jeito.
 * 2. Ele ficou para trás no PBKDF2 com 65536 iterações enquanto o cofre passou
 *    para Argon2id. Manter os dois faria o elo mais fraco definir a segurança
 *    do conjunto, anulando a troca de algoritmo.
 * 3. Era redundante: a tag de autenticação do AES-GCM já detecta senha errada.
 *
 * O que sobrou aqui é só o suficiente para: descobrir se o arquivo antigo
 * existe, conferir a senha contra ele UMA última vez (quando ainda não há
 * cofre criptografado para validar) e depois apagá-lo.
 */
public class MasterPasswordService {

    // Parâmetros do formato antigo. Não mexer: são o que permite ler os
    // master.key já existentes.
    private static final int ITERATIONS = 65536;
    private static final int KEY_LENGTH = 256;

    private final Path file;

    public MasterPasswordService() {
        // Só lê e apaga o master.key antigo: não cria a pasta. (Criar aqui, ao
        // montar o app, derrubava a abertura sem mensagem quando a pasta do
        // cofre não podia ser criada; quem trata isso é a trava de instância.)
        this.file = PasswordStorage.defaultDirectory().resolve("master.key");
    }

    /** true se ainda existe o arquivo antigo nesta máquina. */
    public boolean isRegistered() {
        return Files.exists(file) && file.toFile().length() > 0;
    }

    /**
     * Confere a senha digitada contra o hash antigo: recalcula o hash usando o
     * MESMO salt que foi salvo no cadastro e compara os dois.
     *
     * MessageDigest.isEqual (em vez de Arrays.equals) compara os bytes sempre
     * no mesmo tempo, não importa onde eles diferem. Isso evita um tipo de
     * ataque ("timing attack") que tenta adivinhar a senha medindo quanto
     * tempo a comparação demora.
     */
    public boolean verify(String password) {
        try {
            String content = Files.readString(file).trim();
            String[] parts = content.split(":", 2);
            byte[] salt = Base64.getDecoder().decode(parts[0]);
            byte[] expectedHash = Base64.getDecoder().decode(parts[1]);
            byte[] actualHash = hash(password, salt);
            return MessageDigest.isEqual(expectedHash, actualHash);
        } catch (IOException | RuntimeException e) {
            // Arquivo ausente ou corrompido: não há como validar por aqui.
            return false;
        }
    }

    /**
     * Apaga o master.key. Chamado assim que o cofre criptografado assume a
     * validação da senha — deixar o arquivo no disco só manteria de pé um
     * alvo mais fácil de atacar.
     */
    public void deleteKeyFile() {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // Se não der para apagar agora, o app funciona igual: o arquivo
            // já não é consultado em nenhum fluxo normal.
        }
    }

    /**
     * PBKDF2 é um algoritmo pensado especificamente para hash de senhas
     * (ao contrário de algo como MD5/SHA256 "puro", que é rápido demais e
     * mais fácil de atacar por força bruta).
     */
    private byte[] hash(String password, byte[] salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, ITERATIONS, KEY_LENGTH);
            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return factory.generateSecret(spec).getEncoded();
        } catch (NoSuchAlgorithmException | InvalidKeySpecException e) {
            // Esses erros só aconteceriam se o algoritmo não existisse na
            // JVM, o que não é esperado — por isso viram uma RuntimeException.
            throw new RuntimeException(e);
        }
    }
}
