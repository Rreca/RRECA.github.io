package com.nudos.app;

/** Matches TimerService.timerClass and the timer colors in src/styles.scss. */
enum TimerPalette {
    GREEN(0xFFDCFCE7, 0xFF15803D),
    YELLOW(0xFFFEF9C3, 0xFFA16207),
    RED(0xFFFEE2E2, 0xFFDC2626);

    final int background;
    final int text;

    TimerPalette(int background, int text) {
        this.background = background;
        this.text = text;
    }

    static TimerPalette forTime(int remaining, int total) {
        double fraction = total > 0 ? (double) remaining / total : 0;
        if (fraction > 0.75) return GREEN;
        if (fraction > 0.25) return YELLOW;
        return RED;
    }
}
