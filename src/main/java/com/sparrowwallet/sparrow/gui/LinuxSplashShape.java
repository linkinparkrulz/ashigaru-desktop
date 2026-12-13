package com.sparrowwallet.sparrow.gui;

import com.sun.glass.ui.Window;
import com.sun.jna.NativeLibrary;
import com.sun.jna.NativeLong;
import com.sun.jna.Pointer;
import javafx.stage.Stage;

/** A JavaFX clip only masks scene pixels. X Shape cuts the corners off the actual GTK window,
 * including its input area, on both X11 and XWayland. No compositor or per-frame updates needed. */
final class LinuxSplashShape {
    private LinuxSplashShape() {}

    static void apply(Stage stage) {
        //At startup the splash is the only stage on screen. Never shape a different window or backend.
        var windows = Window.getWindows();
        if(windows.size() != 1) {
            return;
        }
        Window window = windows.get(0);
        if(!window.getClass().getName().equals("com.sun.glass.ui.gtk.GtkWindow") || !stage.getTitle().equals(window.getTitle())) {
            return;
        }

        //Use GTK's own connection on the FX thread so shaping and showing are ordered together.
        NativeLibrary gdk = NativeLibrary.getInstance("libgdk-3.so.0");
        Pointer display = gdk.getFunction("gdk_x11_get_default_xdisplay").invokePointer(new Object[0]);
        if(display == null) {
            return;
        }
        NativeLibrary xext = NativeLibrary.getInstance("libXext.so.6");
        if(xext.getFunction("XShapeQueryExtension").invokeInt(new Object[]{display, new int[1], new int[1]}) == 0) {
            return;
        }
        short[] rows = rectangles(window.getPlatformScaleX());
        //ShapeBounding, ShapeSet, YXBanded. XRectangle is four consecutive 16-bit values.
        xext.getFunction("XShapeCombineRectangles").invokeVoid(new Object[]{display, new NativeLong(window.getNativeWindow()),
                0, 0, 0, rows, rows.length / 4, 0, 3});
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
