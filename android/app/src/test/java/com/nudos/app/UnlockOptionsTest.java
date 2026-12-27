package com.nudos.app;

import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public class UnlockOptionsTest {
    @Test public void cyclesFromCurrentThroughAvailable() {
        int[] expected = {-1, 0, 1, -1};
        for (int i = 0; i < expected.length; i++)
            assertEquals(expected[i], UnlockOptions.choiceIndex(i, 2, true));
    }

    @Test public void handlesMissingCurrentAndEmptyLists() {
        assertEquals(0, UnlockOptions.choiceIndex(0, 2, false));
        assertEquals(1, UnlockOptions.choiceIndex(1, 2, false));
        assertEquals(0, UnlockOptions.choiceIndex(2, 2, false));
        assertEquals(-1, UnlockOptions.choiceIndex(4, 0, false));
        assertEquals(-1, UnlockOptions.choiceIndex(4, 0, true));
    }

    @Test public void anotherIdeaNeverRepeatsImmediately() {
        Random random = new Random(42);
        int current = 0;
        for (int i = 0; i < 100; i++) {
            int next = UnlockOptions.nextIdea(current, random, 3);
            assertTrue(next >= 0 && next < 3 && next != current);
            current = next;
        }
    }
}
