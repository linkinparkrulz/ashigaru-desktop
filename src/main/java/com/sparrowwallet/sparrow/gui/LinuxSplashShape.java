package com.sparrowwallet.sparrow.gui;

import com.sun.glass.ui.Window;
import com.sun.jna.NativeLibrary;
import com.sun.jna.NativeLong;
import com.sun.jna.Pointer;
import javafx.stage.Stage;

/** A JavaFX clip only masks scene pixels. X Shape cuts the corners off the actual GTK window,
 * including its input area, on both X11 and XWayland. No compositor or per-frame updates needed.
 *
 * <p>The shape is the splash's own size, from its top left corner. A tiling window manager (Hyprland, sway, i3) gives the window a size of
 * its own, often the whole screen, with the logo centred in it: the shape then left only that top left corner showing, and the logo
 * outside it was black. So the shape is taken off again ({@link #clear}) once the window is not the size it was shaped for. */
final class LinuxSplashShape {
    private LinuxSplashShape() {}

    /** Shapes the splash. Returns its native window, for {@link #clear}, or 0 when it was left as it is. */
    static long apply(Stage stage) {
        //At startup the splash is the only stage on screen. Never shape a different window or backend.
        var windows = Window.getWindows();
        if(windows.size() != 1) {
            return 0;
        }
        Window window = windows.get(0);
        if(!window.getClass().getName().equals("com.sun.glass.ui.gtk.GtkWindow") || !stage.getTitle().equals(window.getTitle())) {
            return 0;
        }

        //Use GTK's own connection on the FX thread so shaping and showing are ordered together.
        Pointer display = display();
        if(display == null) {
            return 0;
        }
        NativeLibrary xext = NativeLibrary.getInstance("libXext.so.6");
        if(xext.getFunction("XShapeQueryExtension").invokeInt(new Object[]{display, new int[1], new int[1]}) == 0) {
            return 0;
        }
        short[] rows = rectangles(window.getPlatformScaleX());
        //ShapeBounding, ShapeSet, YXBanded. XRectangle is four consecutive 16-bit values.
        xext.getFunction("XShapeCombineRectangles").invokeVoid(new Object[]{display, new NativeLong(window.getNativeWindow()),
                0, 0, 0, rows, rows.length / 4, 0, 3});
        return window.getNativeWindow();
    }

    /** Takes the shape off a window {@link #apply} shaped, so that all of it shows again. On the FX thread, as apply. */
    static void clear(long nativeWindow) {
        Pointer display = display();
        if(display == null || nativeWindow == 0) {
            return;
        }
        //ShapeBounding at 0, 0 set to no mask (None), which is the window's own rectangle, whatever its size
        NativeLibrary.getInstance("libXext.so.6").getFunction("XShapeCombineMask").invokeVoid(new Object[]{display,
                new NativeLong(nativeWindow), 0, 0, 0, new NativeLong(0), 0});
    }

    private static Pointer display() {
        return NativeLibrary.getInstance("libgdk-3.so.0").getFunction("gdk_x11_get_default_xdisplay").invokePointer(new Object[0]);
    }

    static short[] rectangles(double scale) {
        int diameter = (int)Math.round(AshigaruSplashController.ORB * scale);
        double radius = diameter / 2.0;
        short[] rows = new short[4 * (diameter + 1)];
        for(int y = 0; y < diameter; y++) {
            double dy = y + 0.5 - radius;
            int inset = (int)Math.round(radius - Math.sqrt(radius * radius - dy * dy));
            rows[4 * y] = (short)inset;
            rows[4 * y + 1] = (short)y;
            rows[4 * y + 2] = (short)(diameter - 2 * inset);
            rows[4 * y + 3] = 1;
        }
        //The server intersects this region with the current window size. The last rectangle only
        //becomes visible when sizeToScene grows the splash to include the Tor recovery controls.
        rows[4 * diameter + 1] = (short)diameter;
        rows[4 * diameter + 2] = (short)diameter;
        rows[4 * diameter + 3] = (short)(Short.MAX_VALUE - diameter);
        return rows;
    }
}
