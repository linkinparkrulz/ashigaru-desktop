package com.sparrowwallet.sparrow.gui;

import javafx.fxml.FXML;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.TilePane;
import javafx.scene.layout.VBox;

/**
 * The "Guided Tour" tool pane: one card per topic, grouped, as {@link GuidedTours} lists them. A card
 * hands its topic to the main controller, which runs that tour over the real screens.
 */
public class TourLauncherController {
    /** The card width the tiles are laid out at, so a row holds as many as fit */
    private static final double CARD_WIDTH = 236;

    @FXML private VBox topicsBox;

    @FXML
    private void initialize() {
        for (GuidedTours.Group group : GuidedTours.Group.values()) {
            TilePane tiles = new TilePane(12, 12);
            tiles.setPrefTileWidth(CARD_WIDTH);
            tiles.setTileAlignment(Pos.TOP_LEFT);
            tiles.getStyleClass().add("tour-topic-tiles");
            for (GuidedTours.Topic topic : GuidedTours.Topic.values()) {
                if (topic.getGroup() == group) {
                    tiles.getChildren().add(card(topic));
                }
            }
            Label heading = new Label(group.getTitle());
            heading.getStyleClass().add("tour-topic-group");
            topicsBox.getChildren().add(new VBox(8, heading, tiles));
        }
    }

    private Button card(GuidedTours.Topic topic) {
        Label icon = Icons.label(topic.getIcon(), 14, "tour-topic-icon");
        icon.setAlignment(Pos.CENTER);
        Label title = new Label(topic.getTitle());
        title.getStyleClass().add("type-card-title");
        title.setWrapText(true);
        title.setMinHeight(Region.USE_PREF_SIZE);
        HBox.setHgrow(title, Priority.ALWAYS);
        HBox head = new HBox(10, icon, title);
        head.setAlignment(Pos.CENTER_LEFT);

        Label description = new Label(topic.getDescription());
        description.getStyleClass().add("type-card-desc");
        description.setWrapText(true);
        description.setMinHeight(Region.USE_PREF_SIZE);

        VBox body = new VBox(8, head, description);
        if (topic == GuidedTours.Topic.GETTING_STARTED) {
            body.getChildren().add(tag("Start here", "tour-topic-tag-start"));
        } else if (topic.needsWallet()) {
            body.getChildren().add(tag("Needs an open wallet", null));
        }

        //A button's skin measures wrapped text in its graphic at a sliver of the width, which made each card
        //over a thousand pixels tall, so the card measures its content at the width it is actually given
        Button card = new Button() {
            @Override
            protected double computePrefHeight(double width) {
                Insets insets = getInsets();
                double inner = (width < 0 ? CARD_WIDTH : width) - insets.getLeft() - insets.getRight();
                return insets.getTop() + body.prefHeight(inner) + insets.getBottom();
            }

            @Override
            protected double computeMinHeight(double width) {
                return computePrefHeight(width);
            }
        };
        card.setGraphic(body);
        card.getStyleClass().addAll("type-card", "tour-topic-card");
        card.setPrefWidth(CARD_WIDTH);
        card.setMinHeight(Region.USE_PREF_SIZE);
        card.setMaxWidth(Double.MAX_VALUE);
        card.setMaxHeight(Double.MAX_VALUE);
        card.setAlignment(Pos.TOP_LEFT);
        // The first card keeps the id the old Start button had, which the screenshot tests press
        card.setId(topic == GuidedTours.Topic.GETTING_STARTED ? "startTourBtn" : "tour-" + topic.getId());
        card.setOnAction(event -> {
            AshigaruMainController controller = AshigaruGui.get().getMainController();
            if (controller != null) {
                controller.startTopic(topic);
            }
        });
        return card;
    }

    private static Label tag(String text, String style) {
        Label tag = new Label(text);
        tag.getStyleClass().add("tour-topic-tag");
        if (style != null) {
            tag.getStyleClass().add(style);
        }
        tag.setMinWidth(Region.USE_PREF_SIZE);
        return tag;
    }
}
