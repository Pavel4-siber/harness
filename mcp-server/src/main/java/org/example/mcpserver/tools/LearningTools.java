package org.example.mcpserver.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

@Component
public class LearningTools {

    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("EEEE, yyyy-MM-dd HH:mm:ss (VV, xxx)", Locale.ENGLISH);

    @Tool(name = "get_current_time",
            description = "Returns the current date and time in the given IANA time zone, e.g. Europe/Moscow")
    public String getCurrentTime(
            @ToolParam(description = "IANA time zone id, e.g. Europe/Moscow or UTC", required = false)
            String timezone) {
        String zoneId = (timezone == null || timezone.isBlank()) ? "UTC" : timezone;
        try {
            return TIME_FORMAT.format(ZonedDateTime.now(ZoneId.of(zoneId)));
        } catch (DateTimeException e) {
            return "Unknown time zone: " + zoneId;
        }
    }

    @Tool(name = "calculate",
            description = "Performs a basic arithmetic operation on two numbers: add, subtract, multiply or divide")
    public String calculate(
            @ToolParam(description = "Operation: add, subtract, multiply or divide") String operation,
            @ToolParam(description = "First operand") double a,
            @ToolParam(description = "Second operand") double b) {
        return switch (operation.toLowerCase(Locale.ROOT)) {
            case "add" -> format(a + b);
            case "subtract" -> format(a - b);
            case "multiply" -> format(a * b);
            case "divide" -> b == 0 ? "Error: division by zero" : format(a / b);
            default -> "Unknown operation: " + operation + ". Use add, subtract, multiply or divide";
        };
    }

    @Tool(name = "count_words",
            description = "Counts words and characters in the given text")
    public String countWords(
            @ToolParam(description = "Text to analyze") String text) {
        String trimmed = text == null ? "" : text.trim();
        int words = trimmed.isEmpty() ? 0 : trimmed.split("\\s+").length;
        int chars = text == null ? 0 : text.length();
        return "words=" + words + ", characters=" + chars;
    }

    private static String format(double value) {
        return value == Math.rint(value) && !Double.isInfinite(value)
                ? String.valueOf((long) value)
                : String.valueOf(value);
    }

    @Tool(name = "reverse_text",
            description = "Reverses the given text, letter by letter")
    public String reverseText(
            @ToolParam(description = "Text to reverse") String text) {
        return new StringBuilder(text).reverse().toString();
    }
}
