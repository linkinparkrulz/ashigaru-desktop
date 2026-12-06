package com.sparrowwallet.sparrow.gui;

import javafx.scene.control.Control;
import javafx.scene.control.Tooltip;

/**
 * Sets the tooltip text of the account view's action buttons, which is worked out again on every tick and every mix event, without making a
 * new Tooltip each time. The control's tooltip is reused while it is off screen. A tooltip that is on screen is replaced by a new one, as
 * every call used to do, so it closes exactly as it did before.
 */
final class ButtonTooltips {
    private ButtonTooltips() {}

    static void set(Control control, String text) {
        Tooltip current = control.getTooltip();
        if(current != null && !current.isShowing()) {
            current.setText(text);
        } else {
            control.setTooltip(new Tooltip(text));
        }
    }
}
