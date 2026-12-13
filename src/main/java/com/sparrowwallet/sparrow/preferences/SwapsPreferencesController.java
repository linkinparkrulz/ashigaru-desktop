package com.sparrowwallet.sparrow.preferences;

import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.control.UnlabeledToggleSwitch;
import com.sparrowwallet.sparrow.glyphfont.FontAwesome5;
import com.sparrowwallet.sparrow.gui.Icons;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.swap.MoneroNodeCheck;
import com.sparrowwallet.sparrow.swap.MoneroNodes;
import com.sparrowwallet.sparrow.swap.SwapCopy;
import com.sparrowwallet.sparrow.swap.SwapService;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Settings - Swaps. One switch for the whole app, the Monero nodes swaps trust, and how much one swap
 * may lock while this is experimental.
 */
public class SwapsPreferencesController extends PreferencesDetailController {
    @FXML private UnlabeledToggleSwitch swapsEnabled;
    @FXML private Label engineStatus;
    @FXML private TextField maxSwap;
    @FXML private VBox nodeList;
    @FXML private TextField customNode;
    @FXML private Label nodeMessage;
    @FXML private Button checkNodesBtn;
    @FXML private Button addNodeBtn;
    @FXML private Button editNodesBtn;
    @FXML private Label nodeLockNote;
    @FXML private Label nodeLockDetail;
    @FXML private Label nodeLockIcon;
    @FXML private Region statusDot;
    @FXML private VBox nodeCard;
    @FXML private HBox addNodeRow;

    private final List<CheckBox> nodeBoxes = new ArrayList<>();
    private final List<Button> removeButtons = new ArrayList<>();
    //Each node's last check result, beside its address
    private final java.util.Map<String, Label> nodeResults = new java.util.HashMap<>();
    //Edit nodes turns the Enable swaps switch off. Kept until the user turns it back on, including after a tick changes,
    //because that is the moment the Swaps tool and Swap to XMR disappear and are easy to lose.
    private boolean editingNodes;

    @Override
    public void initializeView(Config config) {
        SwapService service = SwapService.get();
        swapsEnabled.setDisable(!service.isAvailable());
        swapsEnabled.setSelected(config.isSwapsEnabled() && service.isAvailable());
        //Swaps already on means the reminder is stale: the switch was turned back on, or the flag was left behind
        if(config.isSwapNodesEditing() && swapsEnabled.isSelected()) {
            config.setSwapNodesEditing(false);
        }
        editingNodes = config.isSwapNodesEditing();
        swapsEnabled.selectedProperty().addListener((observable, oldValue, enabled) -> {
            config.setSwapsEnabled(enabled);
            if(enabled) {
                //The reminder was for the switch Edit nodes turned off; turning it back on ends that
                editingNodes = false;
                config.setSwapNodesEditing(false);
                service.startIfEnabled();
            } else {
                service.stop();
            }
            updateNodeLock();
            if(enabled) {
                showNodeProblem();
            }
        });
        engineStatus.textProperty().bind(service.statusProperty());
        showRunning(service.runningProperty().get());
        service.runningProperty().addListener((observable, wasRunning, running) -> showRunning(running));
        if(!service.isAvailable()) {
            service.startIfEnabled();
        }

        maxSwap.setText(btc(config.getSwapMaxSats()));
        maxSwap.focusedProperty().addListener((observable, wasFocused, focused) -> {
            if(!focused) {
                saveMaxSwap(config);
            }
        });
        maxSwap.setOnAction(event -> saveMaxSwap(config));

        buildNodeList(config);
        customNode.setOnAction(event -> onAddNode());
    }

    private void buildNodeList(Config config) {
        nodeList.getChildren().clear();
        nodeBoxes.clear();
        removeButtons.clear();
        nodeResults.clear();
        List<String> selected = MoneroNodes.getSelected();
        for(MoneroNodes.Node node : MoneroNodes.PUBLIC_NODES) {
            nodeList.getChildren().add(nodeRow(node.name(), node.address(), selected.contains(node.address()), false, config));
        }
        for(String address : config.getSwapCustomMoneroNodes()) {
            nodeList.getChildren().add(nodeRow("Your node", address, selected.contains(address), true, config));
        }
        showNodeProblem();
        updateNodeLock();
    }

    private HBox nodeRow(String name, String address, boolean ticked, boolean custom, Config config) {
        CheckBox box = new CheckBox(name);
        box.setUserData(address);
        box.setSelected(ticked);
        box.setMinWidth(130);
        box.selectedProperty().addListener((observable, oldValue, newValue) -> saveSelection(config));
        nodeBoxes.add(box);

        Label addressLabel = new Label(address);
        addressLabel.getStyleClass().add("node-address");
        box.getStyleClass().add("node-check");
        addressLabel.setMinWidth(0);
        HBox.setHgrow(addressLabel, Priority.ALWAYS);
        Label result = new Label();
        result.setMinWidth(Region.USE_PREF_SIZE);
        nodeResults.put(address, result);
        HBox row = new HBox(10, box, addressLabel, result);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("swaps-node-row");

        if(custom) {
            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            Button remove = new Button("Remove");
            remove.setMinWidth(Region.USE_PREF_SIZE);
            remove.getStyleClass().add("secondary-btn");
            removeButtons.add(remove);
            remove.setOnAction(event -> {
                List<String> customNodes = new ArrayList<>(config.getSwapCustomMoneroNodes());
                customNodes.remove(address);
                config.setSwapCustomMoneroNodes(customNodes);
                List<String> selected = new ArrayList<>(MoneroNodes.getSelected());
                selected.remove(address);
                config.setSwapMoneroNodes(selected);
                buildNodeList(config);
                SwapService.get().restart();
            });
            row.getChildren().addAll(spacer, remove);
        }
        return row;
    }

    @FXML
    private void onAddNode() {
        Config config = Config.get();
        String address = customNode.getText().trim().toLowerCase(Locale.ROOT);
        if(!MoneroNodes.isOnionHostAndPort(address)) {
            showNodeMessage("Enter your node's onion address and RPC port, e.g. abc…xyz.onion:18081.");
            return;
        }
        List<String> customNodes = new ArrayList<>(config.getSwapCustomMoneroNodes());
        if(!customNodes.contains(address) && !MoneroNodes.isPublic(address)) {
            customNodes.add(address);
            config.setSwapCustomMoneroNodes(customNodes);
        }
        List<String> selected = new ArrayList<>(MoneroNodes.getSelected());
        if(!selected.contains(address)) {
            selected.add(address);
            config.setSwapMoneroNodes(selected);
        }
        customNode.clear();
        buildNodeList(config);
        SwapService.get().restart();
    }

    /**
     * The nodes are locked while swaps are on, as the Bitcoin server's settings are while Ashigaru is connected to it:
     * the engine was started with them, and a change that quietly restarted it would pull it out from under a swap. A
     * selection that cannot be used yet stays editable, since the engine is not running on it.
     */
    private void updateNodeLock() {
        boolean locked = swapsEnabled.isSelected() && MoneroNodes.problem(MoneroNodes.getSelected()) == null;
        //Locked, the list is a record of what swaps use: the ticks stay put, and what would change it is not offered
        nodeBoxes.forEach(box -> box.setDisable(locked));
        removeButtons.forEach(button -> {
            button.setVisible(!locked);
            button.setManaged(!locked);
        });
        addNodeRow.setVisible(!locked);
        addNodeRow.setManaged(!locked);
        editNodesBtn.setVisible(locked);
        editNodesBtn.setManaged(locked);
        nodeCard.getStyleClass().removeAll("locked", "editing");
        if(locked) {
            nodeLockIcon.setGraphic(Icons.of(FontAwesome5.Glyph.LOCK, 12));
            nodeLockNote.setText("Locked while swaps are on");
            nodeLockDetail.setText("To change them, choose \"Edit nodes\" on the right. " + SwapCopy.editNodesTurnsSwapsOff());
            nodeCard.getStyleClass().add("locked");
        } else if(editingNodes) {
            //The switch at the top of the page just moved, which is easy to miss from down here. Say that it is off, in the card being edited.
            nodeLockIcon.setGraphic(Icons.of(FontAwesome5.Glyph.EXCLAMATION_TRIANGLE, 12));
            nodeLockNote.setText("Swaps are off");
            nodeLockDetail.setText(SwapCopy.editNodesTurnsSwapsOff() + " The Enable swaps switch is at the top of this page.");
            nodeCard.getStyleClass().add("editing");
        } else {
            nodeLockIcon.setGraphic(Icons.of(FontAwesome5.Glyph.LOCK_OPEN, 12));
            nodeLockNote.setText("Choose the nodes swaps use");
            nodeLockDetail.setText("Tick at least two public nodes, or add your own below.");
        }
    }

    /** The dot beside the status: green while the swap engine runs */
    private void showRunning(boolean running) {
        statusDot.getStyleClass().remove("on");
        if(running) {
            statusDot.getStyleClass().add("on");
        }
    }

    /** Like "Edit Existing Connection" for the server: unlocks the nodes by turning swaps off, unless a swap is relying on them */
    @FXML
    private void onEditNodes() {
        if(SwapService.get().isSwapActive()) {
            showNodeMessage("A swap is running and relies on these nodes. Wait until it has finished, then edit them.");
            return;
        }
        //The switch's own listener turns the engine off and unlocks the nodes. Set the flag first, so that listener
        //draws the "swaps are off" state instead of the ordinary unlocked one.
        editingNodes = true;
        Config.get().setSwapNodesEditing(true);
        swapsEnabled.setSelected(false);
        showNodeMessage("Swaps are off while you change the nodes. " + SwapCopy.editNodesTurnsSwapsOff());
    }

    /**
     * Asks every node in the list, ticked or not, for its block height through Tor. It does not need the swap engine, which runs only while
     * the Swaps screen is open or a swap is under way: from here it used to answer "Turn swaps on first" even with swaps on.
     */
    @FXML
    private void onCheckNodes() {
        String refusal = com.sparrowwallet.sparrow.net.TorOnly.refusal();
        if(refusal != null) {
            showNodeMessage("The nodes are checked through Tor: " + refusal + ".");
            return;
        }
        List<String> nodes = nodeBoxes.stream().map(box -> (String)box.getUserData()).toList();
        checkNodesBtn.setDisable(true);
        nodeResults.values().forEach(label -> {
            label.setText("…");
            label.getStyleClass().removeAll("swaps-good", "swaps-bad");
        });
        showNodeMessage("Asking each node for its block height through Tor. This can take up to a minute.");
        Thread check = new Thread(() -> {
            com.google.gson.JsonArray results = MoneroNodeCheck.check(nodes,
                    url -> AppServices.getHttpClientService().requestString(url, java.util.Map.of()));
            javafx.application.Platform.runLater(() -> showNodeCheck(results));
        }, "Check Monero nodes");
        check.setDaemon(true);
        check.start();
    }

    private void showNodeCheck(com.google.gson.JsonArray check) {
        checkNodesBtn.setDisable(false);
        for(com.google.gson.JsonElement element : check) {
            com.google.gson.JsonObject node = element.getAsJsonObject();
            Label label = nodeResults.get(node.get("node").getAsString());
            if(label != null) {
                boolean ok = node.get("ok").getAsBoolean();
                label.setText(ok ? "✓ online · block " + node.get("height").getAsString() : "✗ no answer");
                label.getStyleClass().removeAll("swaps-good", "swaps-bad");
                label.getStyleClass().add(ok ? "swaps-good" : "swaps-bad");
            }
        }
        List<String> unreachable = SwapService.unreachable(check);
        showNodeMessage(unreachable.isEmpty() ? "Every node answered through Tor." : "Not answering:\n" + String.join("\n", unreachable));
    }

    private void saveSelection(Config config) {
        List<String> selected = nodeBoxes.stream().filter(CheckBox::isSelected).map(box -> (String)box.getUserData()).toList();
        config.setSwapMoneroNodes(new ArrayList<>(selected));
        showNodeProblem();
        SwapService.get().restart();
        updateNodeLock();
    }

    private void showNodeProblem() {
        List<String> selected = MoneroNodes.getSelected();
        String problem = MoneroNodes.problem(selected);
        //Ticks that will be ignored are said now, while they are being chosen, not found out from the status afterwards
        showNodeMessage(problem != null ? problem : MoneroNodes.note(selected));
    }

    private void showNodeMessage(String message) {
        //A tick, a check, or a problem replaces this line. While the nodes were unlocked by Edit nodes, the reminder stays with it.
        if(editingNodes) {
            String reminder = "Swaps are off while you change the nodes. " + SwapCopy.editNodesTurnsSwapsOff();
            if(message == null || message.isEmpty()) {
                message = reminder;
            } else if(!message.contains("turn swaps back on")) {
                message = message + "\n" + reminder;
            }
        }
        nodeMessage.setText(message == null ? "" : message);
        nodeMessage.setVisible(message != null);
        nodeMessage.setManaged(message != null);
        if(message != null && message.contains("turn swaps back on")) {
            if(!nodeMessage.getStyleClass().contains("swaps-off-reminder")) {
                nodeMessage.getStyleClass().add("swaps-off-reminder");
            }
        } else {
            nodeMessage.getStyleClass().remove("swaps-off-reminder");
        }
    }

    private void saveMaxSwap(Config config) {
        try {
            long sats = new BigDecimal(maxSwap.getText().trim()).movePointRight(8).longValueExact();
            if(sats > 0) {
                config.setSwapMaxSats(sats);
            }
        } catch(ArithmeticException | NumberFormatException e) {
            //Leave the saved value
        }
        maxSwap.setText(btc(config.getSwapMaxSats()));
    }

    private static String btc(long sats) {
        return new BigDecimal(sats).movePointLeft(8).stripTrailingZeros().toPlainString();
    }
}
