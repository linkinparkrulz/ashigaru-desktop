package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.scene.Scene;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.skin.VirtualFlow;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * T10: the account tables are refilled with clear() then one addAll() instead of clear() then one add() per row. On a
 * real, shown TableView the two leave the same scroll position, selection, focus and row order, whatever was scrolled
 * to or selected and whether the table grows or shrinks. setAll() is not the same (it keeps the selected index across a
 * refill), which is why the controllers don't use it.
 */
class TableRefreshEquivalenceTest {
    private enum Refill { ONE_BY_ONE, ADD_ALL, SET_ALL }

    @BeforeAll
    static void fx() {
        JavaFXTestSupport.ensureStarted();
        Platform.setImplicitExit(false);
    }

    private static String refill(Refill refill, int scrollTo, int newSize, boolean select, boolean sorted) throws Exception {
        AtomicReference<String> out = new AtomicReference<>();
        JavaFXTestSupport.runAndWait(() -> {
            ObservableList<String> items = FXCollections.observableArrayList();
            for(int i = 0; i < 300; i++) {
                items.add(String.format("r%03d", i));
            }
            TableView<String> table = new TableView<>(items);
            TableColumn<String, String> column = new TableColumn<>("c");
            column.setCellValueFactory(c -> new SimpleStringProperty(c.getValue()));
            table.getColumns().add(column);
            Stage stage = new Stage();
            try {
                stage.setScene(new Scene(table, 300, 300));
                stage.show();
                if(sorted) {
                    column.setSortType(TableColumn.SortType.DESCENDING);
                    table.getSortOrder().add(column);
                }
                table.layout();
                table.scrollTo(scrollTo);
                if(select) {
                    table.getSelectionModel().select(scrollTo + 2);
                }
                table.layout();

                List<String> next = new ArrayList<>();
                for(int i = 0; i < newSize; i++) {
                    next.add(String.format("r%03d", (i * 7) % newSize));
                }
                switch(refill) {
                    case ONE_BY_ONE -> {
                        items.clear();
                        for(String item : next) {
                            items.add(item);
                        }
                    }
                    case ADD_ALL -> {
                        items.clear();
                        items.addAll(next);
                    }
                    case SET_ALL -> items.setAll(next);
                }
                table.layout();
                table.layout();
                VirtualFlow<?> flow = (VirtualFlow<?>)table.lookup(".virtual-flow");
                out.set("first=" + (flow.getFirstVisibleCell() == null ? "none" : flow.getFirstVisibleCell().getIndex()) + " position=" + flow.getPosition()
                        + " selected=" + table.getSelectionModel().getSelectedIndices() + " focus=" + table.getFocusModel().getFocusedIndex()
                        + " items=" + String.join(",", table.getItems()));
            } catch(RuntimeException e) {
                out.set("failed: " + e);
            } finally {
                stage.close();
            }
        });
        assertNotNull(out.get());
        assertFalse(out.get().startsWith("failed"), out.get());
        return out.get();
    }

    @Test
    void clearThenAddAllLeavesTheTableExactlyAsClearThenOneAddPerRow() throws Exception {
        for(int[] scrollAndSize : new int[][] {{0, 300}, {150, 300}, {150, 320}, {150, 100}, {290, 300}, {150, 0}}) {
            for(boolean select : new boolean[] {false, true}) {
                for(boolean sorted : new boolean[] {false, true}) {
                    String oneByOne = refill(Refill.ONE_BY_ONE, scrollAndSize[0], scrollAndSize[1], select, sorted);
                    String addAll = refill(Refill.ADD_ALL, scrollAndSize[0], scrollAndSize[1], select, sorted);
                    assertEquals(oneByOne, addAll, "scroll " + scrollAndSize[0] + ", size " + scrollAndSize[1] + ", select " + select + ", sorted " + sorted);
                }
            }
        }
    }

    @Test
    void setAllWouldKeepTheSelectedIndexSoItIsNotUsed() throws Exception {
        String oneByOne = refill(Refill.ONE_BY_ONE, 150, 300, true, false);
        String setAll = refill(Refill.SET_ALL, 150, 300, true, false);
        assertTrue(oneByOne.contains("selected=[]"), oneByOne);
        assertFalse(setAll.contains("selected=[]"), setAll);
    }
}
