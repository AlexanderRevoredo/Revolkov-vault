package com.revolkov.vault.service;

import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Responsável por CRIPTOGRAFAR e DESCRIPTOGRAFAR o conteúdo do cofre.
 *
 * Dois conceitos importantes aqui:
 *
 * 1) DERIVAÇÃO DE CHAVE
 *    Uma senha digitada por humano ("minhasenha123") não serve diretamente
 *    como chave de criptografia — é curta e previsível demais. Um algoritmo
 *    de derivação pega essa senha + um "salt" aleatório e produz uma chave de
 *    256 bits adequada para o AES, de propósito devagar, para dificultar
 *    ataques que testam milhões de senhas por segundo.
 *
 *    Hoje usamos ARGON2id. Antes era PBKDF2, e o cofre continua sabendo ler
 *    arquivos antigos — ver o comentário sobre KdfParams logo abaixo.
 *
 *    Por que trocar? PBKDF2 só gasta PROCESSAMENTO. Uma placa de vídeo tem
 *    milhares de núcleos e testa senhas em paralelo com enorme vantagem. O
 *    Argon2id, além de tempo, exige MEMÓRIA (aqui, 64 MiB por tentativa): uma
 *    GPU de 24 GB consegue rodar umas poucas centenas de tentativas em
 *    paralelo, em vez de dezenas de milhares. O ataque não fica só mais
 *    lento — perde a vantagem de escala.
 *
 * 2) AES-GCM (criptografia AUTENTICADA)
 *    O GCM não só embaralha os dados: ele também gera uma "etiqueta de
 *    autenticação" (tag). Se alguém alterar um único byte do arquivo — ou se
 *    a senha usada para descriptografar estiver errada — a verificação da tag
 *    falha e a operação lança exceção, em vez de devolver lixo silenciosamente.
 *    Ou seja: o próprio GCM já detecta senha incorreta e arquivo corrompido.
 */
public class VaultCrypto {

    // Identificadores gravados dentro do arquivo do cofre. NUNCA reaproveite
    // um número já usado: é por ele que o app descobre como reabrir arquivos
    // antigos.
    public static final int KDF_PBKDF2_SHA256 = 1;
    public static final int KDF_ARGON2ID = 2;

    // Parâmetros do formato ANTIGO (arquivos gravados antes desta mudança).
    // Ficam aqui apenas para conseguir abrir e migrar esses arquivos.
    private static final int LEGACY_PBKDF2_ITERATIONS = 65536;

    // Parâmetros ATUAIS. Medidos nesta máquina: ~174 ms por derivação.
    // Preferimos subir memória a subir passes, porque é a memória que tira a
    // vantagem da GPU. Como esses números são gravados no arquivo, aumentar
    // depois é trocar a constante — o cofre existente migra sozinho na
    // primeira abertura (ver PasswordStorage.unlock).
    private static final int ARGON2_MEMORY_KIB = 65536;   // 64 MiB por tentativa
    private static final int ARGON2_PASSES = 3;
    private static final int ARGON2_PARALLELISM = 1;

    // Tamanho, em bytes, do salt (o "tempero" aleatório da derivação de chave).
    public static final int SALT_LENGTH = 16;
    // Tamanho do IV (vetor de inicialização). 12 bytes é o valor recomendado
    // para o modo GCM. O IV precisa ser DIFERENTE a cada criptografia — por
    // isso geramos um novo toda vez que salvamos o cofre.
    public static final int IV_LENGTH = 12;
    // Tamanho da chave AES gerada, em bits.
    private static final int KEY_LENGTH_BITS = 256;
    // Tamanho da tag de autenticação, em bits.
    private static final int TAG_LENGTH_BITS = 128;

    /**
     * Tamanho, em bytes, de uma chave AES-256 "embrulhada" (ver
     * PasswordStorage: a chave de conteúdo do cofre, embrulhada por um slot
     * de senha mestre ou de frase de recuperação) — IV + chave + tag de
     * autenticação. Sempre o mesmo tamanho porque a chave embrulhada tem
     * sempre 32 bytes, então o formato do cofre pode tratar isso como um
     * campo de tamanho fixo, sem precisar gravar o comprimento à parte.
     */
    public static final int WRAPPED_KEY_LENGTH = IV_LENGTH + (KEY_LENGTH_BITS / 8) + (TAG_LENGTH_BITS / 8);

    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * Qual algoritmo derivou a chave, e com quais números.
     *
     * Isso existe gravado NO ARQUIVO, e não só no código, por um motivo
     * prático: antes, o número de iterações era uma constante de compilação.
     * Mudar a constante tornaria todo cofre já existente impossível de abrir —
     * perda total das credenciais. Com os parâmetros dentro do arquivo, cada
     * cofre sabe como foi fechado, e o app consegue abrir o antigo e regravar
     * no formato novo.
     *
     * Os três campos são genéricos de propósito, para servirem a algoritmos
     * diferentes:
     *   PBKDF2  -> a = iterações,     b e c não usados
     *   Argon2id-> a = memória (KiB), b = passes, c = paralelismo
     */
    public record KdfParams(int algorithmId, int a, int b, int c) {

        /** O que usamos hoje ao gravar qualquer cofre. */
        public static KdfParams current() {
            return new KdfParams(KDF_ARGON2ID, ARGON2_MEMORY_KIB, ARGON2_PASSES, ARGON2_PARALLELISM);
        }

        /** O que os cofres gravados antes desta mudança usavam. */
        public static KdfParams legacyPbkdf2() {
            return new KdfParams(KDF_PBKDF2_SHA256, LEGACY_PBKDF2_ITERATIONS, 0, 0);
        }

        /** false = o arquivo precisa ser regravado com os parâmetros atuais. */
        public boolean isCurrent() {
            return this.equals(current());
        }

        /** Texto curto para log/diagnóstico — nunca contém segredo. */
        public String describe() {
            return switch (algorithmId) {
                case KDF_PBKDF2_SHA256 -> "PBKDF2-HMAC-SHA256 (" + a + " iteracoes)";
                case KDF_ARGON2ID -> "Argon2id (m=" + a + " KiB, t=" + b + ", p=" + c + ")";
                default -> "algoritmo desconhecido (" + algorithmId + ")";
            };
        }
    }

    /** Gera uma sequência aleatória de bytes (usada para salt e IV). */
    public static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    /**
     * Transforma a senha mestre digitada pelo usuário numa chave AES de 256
     * bits, usando o algoritmo indicado em params.
     *
     * O mesmo trio (senha, salt, params) sempre gera a MESMA chave — é isso
     * que permite abrir de novo, amanhã, um arquivo fechado hoje. E é por isso
     * que params precisa vir do arquivo, e não do código.
     *
     * Recebe char[] em vez de String porque um array pode ser apagado da
     * memória depois do uso, enquanto Strings ficam soltas até o coletor de
     * lixo decidir removê-las.
     */
    public static SecretKey deriveKey(char[] password, byte[] salt, KdfParams params) {
        return switch (params.algorithmId()) {
            case KDF_PBKDF2_SHA256 -> pbkdf2(password, salt, params.a());
            case KDF_ARGON2ID -> argon2id(password, salt, params.a(), params.b(), params.c());
            default -> throw new IllegalStateException(
                    "Cofre gravado por uma versão mais nova do app: " + params.describe());
        };
    }

    /** Algoritmo antigo, mantido só para abrir e migrar cofres já existentes. */
    private static SecretKey pbkdf2(char[] password, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, KEY_LENGTH_BITS);
        byte[] keyBytes = null;
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            keyBytes = factory.generateSecret(spec).getEncoded();
            return new SecretKeySpec(keyBytes, "AES");
        } catch (GeneralSecurityException e) {
            // Só aconteceria se o algoritmo não existisse nesta JVM.
            throw new IllegalStateException("Falha ao derivar a chave de criptografia.", e);
        } finally {
            // O finally roda DEPOIS de o valor de retorno já estar montado, e o
            // construtor do SecretKeySpec copia o array que recebe — então zerar
            // keyBytes aqui apaga a cópia solta sem afetar a chave devolvida.
            // A limpeza da senha também vem para cá: antes, uma exceção no meio
            // do caminho deixava o PBEKeySpec com a senha dentro.
            spec.clearPassword();
            if (keyBytes != null) {
                Arrays.fill(keyBytes, (byte) 0);
            }
            // Nota: a SecretKey intermediária devolvida pelo SecretKeyFactory
            // continua com o material dela na memória. Nesta JVM ela é uma
            // PBKDF2KeyImpl e destroy() lança DestroyFailedException, então não
            // há como apagá-la — sobra para o coletor de lixo.
        }
    }

    /** Algoritmo atual: Argon2id, do Bouncy Castle (implementação em Java puro). */
    private static SecretKey argon2id(char[] password, byte[] salt, int memoryKiB, int passes, int parallelism) {
        byte[] passwordBytes = toUtf8Bytes(password);
        byte[] keyBytes = new byte[KEY_LENGTH_BITS / 8];
        try {
            Argon2Parameters parameters = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                    .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withMemoryAsKB(memoryKiB)
                    .withIterations(passes)
                    .withParallelism(parallelism)
                    .withSalt(salt)
                    .build();
            Argon2BytesGenerator generator = new Argon2BytesGenerator();
            generator.init(parameters);
            generator.generateBytes(passwordBytes, keyBytes);
            return new SecretKeySpec(keyBytes, "AES");
        } finally {
            // Nem a senha em bytes nem esta cópia da chave precisam sobreviver
            // ao método: o SecretKeySpec já guardou a cópia dele.
            Arrays.fill(passwordBytes, (byte) 0);
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    /**
     * Converte char[] em byte[] UTF-8 SEM passar por String.
     *
     * Uma String de senha ficaria na memória até o coletor de lixo decidir
     * removê-la, e não dá para apagá-la na mão. Com arrays, conseguimos
     * zerar o conteúdo assim que ele deixa de ser necessário.
     */
    private static byte[] toUtf8Bytes(char[] password) {
        CharBuffer charBuffer = CharBuffer.wrap(password);
        ByteBuffer byteBuffer = StandardCharsets.UTF_8.encode(charBuffer);
        byte[] bytes = new byte[byteBuffer.remaining()];
        byteBuffer.get(bytes);
        if (byteBuffer.hasArray()) {
            Arrays.fill(byteBuffer.array(), (byte) 0);
        }
        return bytes;
    }

    /**
     * Criptografa um texto e devolve os bytes prontos para gravar no arquivo,
     * no formato: [IV (12 bytes)][dados criptografados + tag].
     *
     * O IV é guardado junto com os dados de propósito: ele não é secreto, mas
     * é obrigatório para conseguir descriptografar depois.
     */
    public static byte[] encrypt(String plainText, SecretKey key) {
        return encryptBytes(plainText.getBytes(StandardCharsets.UTF_8), key);
    }

    /**
     * Faz o caminho inverso de encrypt(): separa o IV do resto e descriptografa.
     *
     * Lança {@link WrongPasswordException} se a chave estiver errada ou se o
     * arquivo tiver sido alterado/corrompido — nos dois casos a verificação da
     * tag do GCM falha, e não há como distinguir um do outro (o que, do ponto
     * de vista de segurança, é justamente o desejado).
     */
    public static String decrypt(byte[] ivAndCipherText, SecretKey key) throws WrongPasswordException {
        return new String(decryptBytes(ivAndCipherText, key), StandardCharsets.UTF_8);
    }

    /**
     * Igual a {@link #encrypt(String, SecretKey)}, mas para dados que já são
     * bytes — usado para "embrulhar" a chave aleatória do conteúdo do cofre
     * (ver PasswordStorage: um slot por senha mestre / frase de recuperação),
     * que não é texto e não deve passar por UTF-8 no meio do caminho.
     */
    public static byte[] encryptBytes(byte[] plain, SecretKey key) {
        try {
            byte[] iv = randomBytes(IV_LENGTH);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            byte[] cipherText = cipher.doFinal(plain);

            // Junta IV + dados criptografados num único array de bytes.
            byte[] result = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, result, 0, iv.length);
            System.arraycopy(cipherText, 0, result, iv.length, cipherText.length);
            return result;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Falha ao criptografar o cofre.", e);
        }
    }

    /** Igual a {@link #decrypt(byte[], SecretKey)}, mas devolve os bytes crus em vez de texto. */
    public static byte[] decryptBytes(byte[] ivAndCipherText, SecretKey key) throws WrongPasswordException {
        try {
            byte[] iv = Arrays.copyOfRange(ivAndCipherText, 0, IV_LENGTH);
            byte[] cipherText = Arrays.copyOfRange(ivAndCipherText, IV_LENGTH, ivAndCipherText.length);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            return cipher.doFinal(cipherText);
        } catch (GeneralSecurityException | RuntimeException e) {
            // RuntimeException entra aqui porque um arquivo truncado faz o
            // copyOfRange devolver algo curto demais para o GCM.
            throw new WrongPasswordException();
        }
    }

    /** Gera uma chave AES-256 aleatória — a chave de CONTEÚDO do cofre (ver PasswordStorage). */
    public static SecretKey randomContentKey() {
        return new SecretKeySpec(randomBytes(KEY_LENGTH_BITS / 8), "AES");
    }

    /** Exceção usada quando a senha mestre não abre o cofre. */
    public static class WrongPasswordException extends Exception {
        public WrongPasswordException() {
            super("Não foi possível abrir o cofre: senha mestre incorreta ou arquivo corrompido.");
        }
    }
}
