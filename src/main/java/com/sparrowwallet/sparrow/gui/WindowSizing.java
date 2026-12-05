package com.sparrowwallet.sparrow.gui;

/**
 * The main window's size. The window cannot be made smaller than 1280 x 800, so every layout has the same
 * room: the widest of them, the swap offers table, needs about 700px, and content gets the window's width
 * less the 252px sidebar and the page's own 44px of padding: 984px at the minimum.
 *
 * <p>The first time it opens it takes most of the screen (80% of the usable width, 85% of the height) and
 * never less than the minimum: a fixed 1280 x 800 is a quarter of a 2560 x 1440 monitor. After that it
 * reopens at the size it was left ({@link MainWindowPlacement}).
 *
 * <p>A window larger than the usable screen greys out maximize and refuses tiling, so every size is
 * capped at the screen. On a screen narrower than the minimum, the layouts fall back to their
 * narrow forms.
 */
public final class WindowSizing {
    /** The smallest the window can be: the same as the size it opens at */
    public static final double MIN_WIDTH = 1280;
    public static final double MIN_HEIGHT = 800;
    public static final double DEFAULT_WIDTH = 1280;
    public static final double DEFAULT_HEIGHT = 800;

    private WindowSizing() {}

    /** Of the usable screen, how much the window takes the first time it opens */
    static final double FIRST_WIDTH_SHARE = 0.80;
    static final double FIRST_HEIGHT_SHARE = 0.85;

    /** The window's first width on a screen with this much usable width */
    public static double width(double usableWidth) {
        return Math.min(Math.max(DEFAULT_WIDTH, Math.floor(usableWidth * FIRST_WIDTH_SHARE)), usableWidth);
    }

    public static double height(double usableHeight) {
        return Math.min(Math.max(DEFAULT_HEIGHT, Math.floor(usableHeight * FIRST_HEIGHT_SHARE)), usableHeight);
    }

    /**
     * How far inside the usable screen a minimum capped by it stays. Mutter-based window managers (Cinnamon's Muffin,
     * GNOME's Mutter) take away maximize from a window whose minimum reaches the usable area: equal is enough. On a
     * 1366 x 768 laptop the minimum height was exactly the usable height, so the window could not be maximized to fit.
     */
    static final double MAXIMIZE_ROOM = 1;

    /** The narrowest the user can drag the window */
    public static double minWidth(double usableWidth) {
        return Math.min(MIN_WIDTH, usableWidth - MAXIMIZE_ROOM);
    }

    public static double minHeight(double usableHeight) {
        return Math.min(MIN_HEIGHT, usableHeight - MAXIMIZE_ROOM);
    }
}
