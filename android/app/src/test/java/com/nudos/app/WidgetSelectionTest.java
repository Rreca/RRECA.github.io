package com.nudos.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class WidgetSelectionTest {
    private final WidgetDataModel data = WidgetDataModel.empty();

    private void add(String id, Integer minutes) {
        data.addTask(new WidgetDataModel.CurrentKnot(id, "Tarea", minutes, "Paso " + id));
    }

    @Test public void emptyAndSingle() {
        assertNull(data.selected(null));
        add("a", null);
        assertEquals("a", data.selected(null).id);
        assertEquals(300, WidgetDataModel.computeTimerSeconds(data.selected(null).estMinutes));
    }

    @Test public void limitsToThreeDistinctIds() {
        add("a", 1);
        add("a", 1);
        add("b", 2);
        add("c", 3);
        add("d", 4);
        assertEquals(3, data.tasks.size());
        assertNull(data.find("d"));
        assertEquals("a", data.selected("missing").id);
    }

    @Test public void lastChoiceControlsTimerAndStepEvenWithIdenticalTitles() {
        add("a", 1);
        add("b", 2);
        add("c", 3);
        assertEquals("a", data.selected(null).id);
        assertEquals("c", data.selected("c").id);
        WidgetDataModel.CurrentKnot last = data.selected("b");
        assertEquals("Paso b", last.nextStep);
        assertEquals(120, WidgetDataModel.computeTimerSeconds(last.estMinutes));
    }
}
