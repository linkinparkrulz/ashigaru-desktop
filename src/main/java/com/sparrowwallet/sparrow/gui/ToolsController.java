package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.swap.SwapService;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.fxml.Initializable;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.control.Toggle;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import org.controlsfx.glyphfont.Glyph;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URL;
import java.util.ResourceBundle;

public class ToolsController implements Initializable {
    private static final Logger log = LoggerFactory.getLogger(ToolsController.class);

    @FXML private ToggleGroup toolsMenu;
    @FXML private ToggleButton bip47VerifierButton;
    @FXML private ToggleButton bip47SignerButton;
    @FXML private ToggleButton payNymButton;
    @FXML private ToggleButton statsButton;
    @FXML private ToggleButton logsButton;
    @FXML private ToggleButton tourButton;
    @FXML private ToggleButton swapsButton;
    @FXML private StackPane toolsPane;

    private Toggle requested;

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        toolsMenu.selectedToggleProperty().addListener((observable, oldValue, selectedToggle) -> {
            if(selectedToggle == null) {
                oldValue.setSelected(true);
                return;
            }

            if(selectedToggle == bip47VerifierButton) {
                setToolPane("bip47-message-verifier.fxml");
            } else if(selectedToggle == bip47SignerButton) {
                setToolPane("bip47-message-signer.fxml");
            } else if(selectedToggle == payNymButton) {
                setToolPane("paynym.fxml");
            } else if(selectedToggle == statsButton) {
                setToolPane("stats.fxml");
            } else if(selectedToggle == logsButton) {
                setToolPane("logs.fxml");
            } else if(selectedToggle == tourButton) {
                setToolPane("tour-launcher.fxml");
            } else if(selectedToggle == swapsButton) {
                setToolPane("swaps.fxml");
            }
        });

        boolean swaps = SwapService.get().isEnabled();
        swapsButton.setVisible(swaps);
        swapsButton.setManaged(swaps);

        // Select whichever tool is listed first rather than naming one, so the highlight follows
        // the sidebar order. getToggles() is in FXML declaration order.
        Platform.runLater(() -> {
            if(requested != null) {
                toolsMenu.selectToggle(requested);
            } else if(!toolsMenu.getToggles().isEmpty()) {
                toolsMenu.selectToggle(toolsMenu.getToggles().get(0));
            }
        });
    }

    //The tools are tabs across the top. As a second sidebar they needed a collapse-to-icons mode to
    //leave Swaps enough width; as tabs they take none, so that mode is gone.

    /** The tools, so a caller can name one without knowing its button */
    public enum Tool {
        TOUR, VERIFIER, SIGNER, PAYNYM, STATS, LOGS, SWAPS
    }

    /** Opens on Swaps instead of the first tool, e.g. after choosing a Badbank coin to swap */
    public void showSwaps() {
        show(Tool.SWAPS);
    }

    /** Opens on the given tool instead of the first one, or switches to it if Tools is already showing */
    public void show(Tool tool) {
        ToggleButton button = switch(tool) {
            case TOUR -> tourButton;
            case VERIFIER -> bip47VerifierButton;
            case SIGNER -> bip47SignerButton;
            case PAYNYM -> payNymButton;
            case STATS -> statsButton;
            case LOGS -> logsButton;
            case SWAPS -> swapsButton;
        };
        //A hidden tool (Swaps while swaps are off) cannot be opened
        if(!button.isVisible()) {
            return;
        }
        requested = button;
        if(toolsMenu.getSelectedToggle() != null) {
            toolsMenu.selectToggle(button);
        }
    }

    /** The tool showing, or null before the first one is chosen */
    public Tool selected() {
        Toggle toggle = toolsMenu.getSelectedToggle();
        if(toggle == tourButton) return Tool.TOUR;
        if(toggle == bip47VerifierButton) return Tool.VERIFIER;
        if(toggle == bip47SignerButton) return Tool.SIGNER;
        if(toggle == payNymButton) return Tool.PAYNYM;
        if(toggle == statsButton) return Tool.STATS;
        if(toggle == logsButton) return Tool.LOGS;
        if(toggle == swapsButton) return Tool.SWAPS;
        return null;
    }

    private void setToolPane(String fxmlName) {
        toolsPane.getChildren().clear();

        try {
            FXMLLoader toolLoader = new FXMLLoader(AppServices.class.getResource("gui/" + fxmlName));
            Node toolNode = toolLoader.load();
            //Scroll rather than clip: a tool narrower or shorter than its content otherwise loses
            //whatever lies past the edge. fitToHeight still lets the Logs text area fill the height.
            ScrollPane scrollPane = new ScrollPane(toolNode);
            scrollPane.setFitToWidth(true);
            scrollPane.setFitToHeight(true);
            scrollPane.getStyleClass().add("preferences-scroll");
            toolsPane.getChildren().add(scrollPane);
        } catch(Exception e) {
            log.error("Could not load tool pane: " + fxmlName, e);
            throw new IllegalStateException("Can't find tool pane: " + fxmlName, e);
        }
    }
}
