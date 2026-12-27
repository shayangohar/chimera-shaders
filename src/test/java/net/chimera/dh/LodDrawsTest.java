// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class LodDrawsTest {
    /** Notes the calls as text: a page's name, or a draw's first record, records and section. */
    private static final class Notes implements LodDraws.Sink {
        final List<String> calls = new ArrayList<>();

        @Override
        public void page(LodPages.Page page) {
            calls.add(((Named) page).name);
        }

        @Override
        public void draw(int first, int records, int section) {
            calls.add(first + "+" + records + " in " + section);
        }
    }

    private static final class Named extends LodPages.Page {
        final String name;

        Named(String name) {
            super(LodPages.Kind.SOLID.pageBytes, LodPages.Kind.SOLID);
            this.name = name;
        }

        @Override
        long address() {
            return 0;
        }

        @Override
        void destroy() {
        }
    }

    private static LodDraws draws(Named near, Named far) {
        LodDraws draws = new LodDraws(1);
        draws.add(new LodPages.Range(near, 0, 10), 0);
        draws.add(new LodPages.Range(far, 64, 20), 1);
        draws.add(new LodPages.Range(near, 128, 40000), 2);
        return draws;
    }

    @Test
    void solidsGoPageByPage() {
        Notes notes = new Notes();
        draws(new Named("one"), new Named("two")).byPage(notes);
        assertEquals(List.of("one", "0+10 in 0", "128+16384 in 2", "16512+16384 in 2", "32896+7232 in 2", "two",
                "64+20 in 1"), notes.calls);
    }

    @Test
    void waterGoesFarToNear() {
        Notes notes = new Notes();
        draws(new Named("one"), new Named("two")).farToNear(notes);
        assertEquals(List.of("one", "128+16384 in 2", "16512+16384 in 2", "32896+7232 in 2", "two", "64+20 in 1",
                "one", "0+10 in 0"), notes.calls);
    }

    /** A record of six quads reaches the end of the shared indices sooner. */
    @Test
    void boxesAreSplitByTheirQuads() {
        LodDraws draws = new LodDraws(6);
        draws.add(new LodPages.Range(new Named("page"), 0, 3000), 5);
        Notes notes = new Notes();
        draws.byPage(notes);
        assertEquals(List.of("page", "0+2730 in 5", "2730+270 in 5"), notes.calls);
    }
}
