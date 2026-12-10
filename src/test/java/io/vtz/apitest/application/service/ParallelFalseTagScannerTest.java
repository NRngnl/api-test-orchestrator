package io.vtz.apitest.application.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ParallelFalseTagScannerTest {
    @Test
    void reportsFeatureLevelAndScenarioLevelTagLines() {
        String feature = """
                @parallel=false
                Feature: sample

                  @smoke @parallel=false
                  Scenario: first
                    * def value = 1

                  Scenario: second
                    * def value = 2

                    @parallel=false
                  Scenario Outline: third
                    * def value = <n>
                    Examples:
                      | n |
                      | 1 |
                """;

        assertEquals(List.of(1, 4, 11), ParallelFalseTagScanner.lineNumbers(feature));
    }

    @Test
    void ignoresCommentsStepTextAndDocStrings() {
        String feature = """
                Feature: sample

                # @parallel=false
                  Scenario: first
                    # @parallel=false
                    * def label = '@parallel=false'
                    * print 'tag @parallel=false'
                    * def body =
                    \"\"\"
                    @parallel=false
                    \"\"\"
                    * def inline = \"\"\"@parallel=false\"\"\"

                  @parallel=false
                  Scenario: second
                    * def value = 1
                """;

        assertEquals(List.of(14), ParallelFalseTagScanner.lineNumbers(feature));
    }

    @Test
    void resumesScanningAfterDocStringCloses() {
        String feature = "Feature: sample\n"
                + "Scenario: first\n"
                + "  * text body = \"\"\"\n"
                + "  @parallel=false\n"
                + "  \"\"\"\n"
                + "@parallel=false\n"
                + "Scenario: second\n";

        assertEquals(List.of(6), ParallelFalseTagScanner.lineNumbers(feature));
    }

    @Test
    void delimiterInsideStepTextDoesNotHideLaterTags() {
        String feature = "Feature: sample\n"
                + "Scenario: first\n"
                + "  * def quote = 'a \"\"\" inside text'\n"
                + "@parallel=false\n"
                + "Scenario: second\n";

        assertEquals(List.of(4), ParallelFalseTagScanner.lineNumbers(feature));
    }

    @Test
    void ignoresBacktickDocStringsAndOtherDelimitersInsideThem() {
        String feature = "Feature: sample\n"
                + "Scenario: first\n"
                + "  * text body =\n"
                + "  ```\n"
                + "  \"\"\"\n"
                + "  @parallel=false\n"
                + "  ```\n"
                + "@parallel=false\n"
                + "Scenario: second\n";

        assertEquals(List.of(8), ParallelFalseTagScanner.lineNumbers(feature));
    }

    @Test
    void matchesOnlyTheExactTagToken() {
        String feature = """
                @parallel=true @parallelism=false @parallel=falsey @parallel
                Feature: sample
                @lock=db @parallel=false
                Scenario: first
                """;

        assertEquals(List.of(3), ParallelFalseTagScanner.lineNumbers(feature));
    }

    @Test
    void reportsEachOccurrenceAndStopsAtTrailingComment() {
        String feature = "@parallel=false @parallel=false # @parallel=false\nFeature: sample\n";

        assertEquals(List.of(1, 1), ParallelFalseTagScanner.lineNumbers(feature));
    }

    @Test
    void countsLinesAcrossWindowsAndUnixLineEndings() {
        String feature = "Feature: sample\r\n\r\n  @parallel=false\r\n  Scenario: first\n    * def a = 1\n  @parallel=false\n";

        assertEquals(List.of(3, 6), ParallelFalseTagScanner.lineNumbers(feature));
    }

    @Test
    void emptyTextHasNoOccurrences() {
        assertEquals(List.of(), ParallelFalseTagScanner.lineNumbers(""));
    }
}
