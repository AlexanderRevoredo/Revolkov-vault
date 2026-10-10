package com.revolkov.vault.service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

/**
 * Consulta a API pública "Pwned Passwords" do Have I Been Pwned para descobrir
 * se uma senha já apareceu em vazamentos conhecidos — SEM enviar a senha.
 *
 * Modelo k-anonymity:
 *   1. calcula o SHA-1 da senha localmente (40 caracteres hexadecimais);
 *   2. envia à API SÓ os 5 primeiros caracteres desse hash (o "prefixo");
 *   3. a API devolve ~800-1000 linhas "SUFIXO:CONTAGEM", uma para cada hash
 *      conhecido que começa com aquele prefixo;
 *   4. a comparação do sufixo restante (35 caracteres) é feita AQUI.
 *
 * Ou seja: a senha nunca sai da máquina, e o prefixo de 5 caracteres casa
 * com um milhar de hashes diferentes — a API não tem como saber qual era.
 *
 * Sobre o SHA-1: ele é fraco para RESISTÊNCIA A COLISÃO, mas aqui não é
 * fronteira de segurança nenhuma — é só a chave de busca que a API exige.
 * NÃO troque por SHA-256: a API só entende SHA-1.
 *
 * A parte de rede fica atrás da interface {@link RangeFetcher} para poder ser
 * trocada por uma versão falsa em teste, sem depender da internet.
 */
public class PwnedPasswordsClient {

    /** Busca as linhas de sufixos que a API tem para um prefixo de 5 hex. */
    public interface RangeFetcher {
        String fetch(String prefix) throws IOException;
    }

    private final RangeFetcher fetcher;

    public PwnedPasswordsClient() {
        this(new HttpRangeFetcher());
    }

    public PwnedPasswordsClient(RangeFetcher fetcher) {
        this.fetcher = fetcher;
    }

    /**
     * Quantas vezes a senha aparece nos vazamentos conhecidos pelo HIBP.
     * 0 = não encontrada.
     *
     * Lança {@link IOException} se a consulta não puder ser feita (sem
     * internet, API fora do ar, timeout). Quem chama deve tratar isso como
     * "não deu para verificar agora", NUNCA como "senha limpa".
     */
    public long prevalence(String password) throws IOException {
        String hash = sha1Hex(password);        // 40 chars, MAIÚSCULAS
        String prefix = hash.substring(0, 5);
        String suffix = hash.substring(5);

        String body = fetcher.fetch(prefix);
        for (String line : body.split("\\r?\\n")) {
            String[] parts = line.split(":", 2);
            if (parts.length == 2 && parts[0].equalsIgnoreCase(suffix)) {
                try {
                    return Long.parseLong(parts[1].trim());
                } catch (NumberFormatException e) {
                    return 0;
                }
            }
        }
        // Linhas com contagem 0 (as "iscas" do Add-Padding) simplesmente não
        // casam com nenhum sufixo real; não precisam de tratamento especial.
        return 0;
    }

    static String sha1Hex(String password) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            byte[] digest = sha1.digest(password.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().withUpperCase().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            // SHA-1 é obrigatório em toda JVM; este ramo nunca acontece.
            throw new IllegalStateException(e);
        }
    }

    /**
     * Implementação real: um GET HTTPS para api.pwnedpasswords.com/range/PREFIXO.
     *
     * - "Add-Padding: true" faz a API misturar entradas-isca (contagem 0) na
     *   resposta, para que o TAMANHO dela não denuncie quantos hashes reais
     *   existem naquele prefixo.
     * - User-Agent descritivo porque a API rejeita agentes genéricos.
     * - Timeout curto: se a rede travar, é melhor falhar rápido com uma
     *   mensagem do que deixar "Verificando..." preso para sempre.
     */
    static final class HttpRangeFetcher implements RangeFetcher {
        private static final Duration TIMEOUT = Duration.ofSeconds(8);

        // Criado só na 1ª consulta: montar um HttpClient sobe uma thread de
        // seletor. Como a verificação vem desligada por padrão, quem nunca usa
        // o recurso não paga esse custo.
        private HttpClient http;

        private HttpClient client() {
            if (http == null) {
                http = HttpClient.newBuilder()
                        .connectTimeout(TIMEOUT)
                        .followRedirects(HttpClient.Redirect.NORMAL)
                        .build();
            }
            return http;
        }

        @Override
        public String fetch(String prefix) throws IOException {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.pwnedpasswords.com/range/" + prefix))
                    .timeout(TIMEOUT)
                    .header("Add-Padding", "true")
                    .header("User-Agent", "REVOLKOV-VAULT/1.0")
                    .GET()
                    .build();
            try {
                HttpResponse<String> response =
                        client().send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (response.statusCode() != 200) {
                    throw new IOException("HIBP respondeu HTTP " + response.statusCode());
                }
                return response.body();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("consulta interrompida", e);
            }
        }
    }
}
