package dev.fugu.soundboard;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SoundboardPagingTest {
    @Test
    void fiftyFourSlotMenuShowsFortyFiveSoundsPerPage() {
        assertEquals(45, SoundboardPaging.perPage(54));
        assertEquals(2, SoundboardPaging.pageCount(48, 45));
        assertEquals(3, SoundboardPaging.pageCount(91, 45));
    }

    @Test
    void pageRangesDoNotOverlapAndKeepTheFiftyFirstSound() {
        assertEquals(0, SoundboardPaging.from(0, 45));
        assertEquals(45, SoundboardPaging.to(0, 45, 100));
        assertEquals(45, SoundboardPaging.from(1, 45));
        assertEquals(90, SoundboardPaging.to(1, 45, 100));
        assertEquals(90, SoundboardPaging.from(2, 45));
        assertEquals(100, SoundboardPaging.to(2, 45, 100));
    }

    @Test
    void emptyAndSmallMenusStillHaveOnePage() {
        assertEquals(1, SoundboardPaging.pageCount(0, 45));
        assertEquals(0, SoundboardPaging.clampPage(5, 3, 45));
        assertEquals(0, SoundboardPaging.clampPage(-3, 100, 45));
        assertEquals(2, SoundboardPaging.clampPage(99, 100, 45));
    }
}
