package com.revolkov.vault.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AccountMaskTest {

    @Test
    void hidesMostOfTheLocalPart() {
        assertEquals("al***@gmail.com", AccountMask.mask("alexander@gmail.com"));
        assertEquals("jo***@empresa.com.br", AccountMask.mask("  joao.silva@empresa.com.br "));
    }

    @Test
    void lengthOfTheNameDoesNotLeak() {
        assertEquals("ab***@x.io", AccountMask.mask("abcd@x.io"));
        assertEquals("ab***@x.io", AccountMask.mask("abcdefghijklmnop@x.io"));
    }

    @Test
    void shortNamesKeepOnlyOneCharacter() {
        assertEquals("a***@x.io", AccountMask.mask("a@x.io"));
        assertEquals("a***@x.io", AccountMask.mask("abc@x.io"));
    }

    @Test
    void doesNotSplitSurrogatePairs() {
        assertEquals("😀***@x.io", AccountMask.mask("😀b@x.io"));
    }

    @Test
    void nonEmailsAreUnchanged() {
        assertEquals("alexander", AccountMask.mask("alexander"));
        assertEquals("", AccountMask.mask(""));
        assertEquals("", AccountMask.mask(null));
        assertEquals("@handle", AccountMask.mask("@handle"));
        assertEquals("user@", AccountMask.mask("user@"));
        assertFalse(AccountMask.isEmail("nome com @ espaço"));
        assertTrue(AccountMask.isEmail("a@b"));
    }
}
