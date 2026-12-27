package com.nudos.app;

import java.util.Random;

final class UnlockOptions {
    // -1 keeps the current knot, or the generic suggestion if the list is empty.
    static int choiceIndex(int position, int count, boolean hasCurrent) {
        int offset = hasCurrent ? 1 : 0;
        return count == 0 ? -1 : position % (count + offset) - offset;
    }

    static int nextIdea(int current, Random random, int count) {
        return count < 2 ? 0 : (current + 1 + random.nextInt(count - 1)) % count;
    }
}
