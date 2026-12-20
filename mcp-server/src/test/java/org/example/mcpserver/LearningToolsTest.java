package org.example.mcpserver;

import org.example.mcpserver.tools.LearningTools;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LearningToolsTest {

    private final LearningTools tools = new LearningTools();

    @Test
    void calculatesBasicOperations() {
        assertEquals("5", tools.calculate("add", 2, 3));
        assertEquals("2.5", tools.calculate("divide", 5, 2));
        assertEquals("Error: division by zero", tools.calculate("divide", 1, 0));
    }

    @Test
    void countsWords() {
        assertEquals("words=3, characters=15", tools.countWords("hello big world"));
        assertEquals("words=0, characters=0", tools.countWords(""));
    }

    @Test
    void returnsTimeAndHandlesBadZone() {
        assertTrue(tools.getCurrentTime("Europe/Moscow").contains("Europe/Moscow"));
        assertTrue(tools.getCurrentTime("Nope/Nowhere").startsWith("Unknown time zone"));
    }

    @Test
    void returnsReverseText() {
        assertEquals("koob", tools.reverseText("book"));
    }
}
