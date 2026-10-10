package com.revolkov.vault.service;

import com.revolkov.vault.service.MasterPasswordPolicy.Verdict;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class MasterPasswordPolicyTest extends VaultTestSupport {

    @Test
    void vaziaEhRecusada() {
        assertEquals(Verdict.EMPTY, MasterPasswordPolicy.check(""));
        assertEquals(Verdict.EMPTY, MasterPasswordPolicy.check("   "));
        assertEquals(Verdict.EMPTY, MasterPasswordPolicy.check(null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "Aa1!aa", "k7#Qz9$wLp2"})
    void curtaEhRecusada(String candidate) {
        assertEquals(Verdict.TOO_SHORT, MasterPasswordPolicy.check(candidate));
    }

    @ParameterizedTest
    @ValueSource(strings = {"password1234", "Password123!", "iloveyou2024", "P@ssw0rd2024"})
    void comumEhRecusada(String candidate) {
        assertEquals(Verdict.COMMON, MasterPasswordPolicy.check(candidate), candidate);
    }

    @ParameterizedTest
    @ValueSource(strings = {"aaaaaaaaaaaa", "123456789012", "abcdefghijkl", "Senha123!Senha123!", "abcabcabcabc", "qwertyuiop12", "senha123456!"})
    void fracaEhRecusada(String candidate) {
        assertNotEquals(Verdict.OK, MasterPasswordPolicy.check(candidate), candidate);
    }

    @ParameterizedTest
    @ValueSource(strings = {"k7#Qz9$wLp2!", "cavalo-bateria-grampo-azul", "Minha tia toca tuba às 3h"})
    void boasSaoAceitas(String candidate) {
        assertEquals(Verdict.OK, MasterPasswordPolicy.check(candidate), candidate);
    }

    /** A regra é só para escolher senha nova: um cofre com senha curta continua abrindo. */
    @Test
    void cofreComSenhaCurtaContinuaAbrindo() throws Exception {
        assertEquals(Verdict.TOO_SHORT, MasterPasswordPolicy.check("abc"));
        PasswordStorage created = PasswordStorage.createNew("abc".toCharArray());
        created.saveAll(someEntries(2));

        PasswordStorage reopened = PasswordStorage.unlock("abc".toCharArray());
        assertSameEntries(someEntries(2), reopened.loadAll());
    }

    @Test
    void cofreDeExemploAbreIndependenteDaRegra() throws Exception {
        Files.write(vaultFile(), fixture("v2-sem-frase.dat"));
        assertSameEntries(fixtureEntries("A"), PasswordStorage.unlock(FIXTURE_PASSWORD_1.toCharArray()).loadAll());
    }
}
