package com.revolkov.vault.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.revolkov.vault.model.PasswordEntry;

import java.util.List;

import org.junit.jupiter.api.Test;

class VaultMergeTest {

    private static final String SUFFIX = "(do computador)";

    private static PasswordEntry login(String service, String password, long now) {
        return new PasswordEntry(service, "a@b.c", password, "", "", true, true, true, true, 16).asNew(now);
    }

    private static PasswordEntry byId(VaultMerge.Result r, String id) {
        return r.entries().stream().filter(e -> e.getId().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void addsNewAndKeepsOwn() {
        PasswordEntry onlyMine = login("Nubank", "x", 1_000);
        PasswordEntry onlyThere = login("Steam", "y", 2_000);

        VaultMerge.Result r = VaultMerge.merge(List.of(onlyMine), List.of(onlyThere), SUFFIX);

        assertEquals(1, r.added());
        assertEquals(0, r.keptBoth());
        assertEquals(2, r.entries().size());
    }

    @Test
    void identicalItemChangesNothing() {
        PasswordEntry shared = login("GitHub", "same", 1_000);
        VaultMerge.Result r = VaultMerge.merge(List.of(shared), List.of(shared), SUFFIX);
        assertEquals(1, r.unchanged());
        assertEquals(1, r.entries().size());
    }

    @Test
    void differentVersionsAreBothKeptAndNothingIsReplaced() {
        PasswordEntry original = login("GitHub", "old", 1_000);
        PasswordEntry editedThere = login("GitHub", "new", 0).editedFrom(original, 5_000);

        VaultMerge.Result r = VaultMerge.merge(List.of(original), List.of(editedThere), SUFFIX);

        assertEquals(1, r.keptBoth());
        assertEquals(2, r.entries().size());
        assertEquals("old", byId(r, original.getId()).getPassword()); // o daqui fica intacto
        PasswordEntry copy = r.entries().stream().filter(e -> !e.getId().equals(original.getId())).findFirst().orElseThrow();
        assertEquals("new", copy.getPassword());
        assertEquals("GitHub (do computador)", copy.getService());
    }

    @Test
    void anOlderIncomingVersionIsAlsoKeptBesideTheLocalEdit() {
        PasswordEntry original = login("GitHub", "old", 1_000);
        PasswordEntry editedHere = login("GitHub", "mine", 0).editedFrom(original, 9_000);

        VaultMerge.Result r = VaultMerge.merge(List.of(editedHere), List.of(original), SUFFIX);

        assertEquals("mine", byId(r, original.getId()).getPassword());
        assertEquals(1, r.keptBoth());
    }

    @Test
    void repeatingTheSameMergeDoesNotDuplicateCopies() {
        PasswordEntry original = login("GitHub", "old", 1_000);
        PasswordEntry editedThere = login("GitHub", "new", 0).editedFrom(original, 5_000);

        VaultMerge.Result first = VaultMerge.merge(List.of(original), List.of(editedThere), SUFFIX);
        VaultMerge.Result second = VaultMerge.merge(first.entries(), List.of(editedThere), SUFFIX);

        assertEquals(2, second.entries().size());
        assertEquals(0, second.keptBoth());
        assertEquals(1, second.unchanged());
    }

    @Test
    void favoriteOrTagsAloneDoNotCreateACopy() {
        PasswordEntry original = login("GitHub", "same", 1_000);
        PasswordEntry starred = original.withFavorite(true).withTags(List.of("trabalho"));
        VaultMerge.Result r = VaultMerge.merge(List.of(original), List.of(starred), SUFFIX);
        assertEquals(1, r.entries().size());
        assertTrue(r.unchanged() == 1);
    }

    @Test
    void trashedIncomingItemsAreIgnored() {
        PasswordEntry gone = login("Old", "z", 1_000).trashed(2_000);
        VaultMerge.Result r = VaultMerge.merge(List.of(), List.of(gone), SUFFIX);
        assertEquals(0, r.entries().size());
        assertEquals(0, r.added());
    }
}
