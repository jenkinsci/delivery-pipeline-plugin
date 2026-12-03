/*
This file is part of Delivery Pipeline Plugin.

Delivery Pipeline Plugin is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

Delivery Pipeline Plugin is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with Delivery Pipeline Plugin.
If not, see <http://www.gnu.org/licenses/>.
*/
package se.diabol.jenkins.pipeline.consolidated;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import se.diabol.jenkins.pipeline.consolidated.ConsolidatedRuns.Target;

/** How a run cuts the pipelines into batches: in order, so many to a batch, and those that run alone by themselves. */
class ConsolidatedBatchesTest {

    /** Targets from a pattern: a letter for a pipeline that shares its batch, a capital for one that runs alone. */
    private static List<Target> targets(String pattern) {
        List<Target> targets = new ArrayList<>();
        for (char c : pattern.toCharArray()) {
            String name = String.valueOf(c);
            targets.add(new Target(name, name, null, -1, Character.isUpperCase(c)));
        }
        return targets;
    }

    private static String batches(String pattern, int size) {
        return Arrays.toString(ConsolidatedRuns.batchesOf(targets(pattern), size));
    }

    @Test
    void withoutOneThatRunsAloneTheBatchesAreCutByPositionAsBefore() {
        for (int size = 1; size <= 5; size++) {
            for (int n = 0; n <= 11; n++) {
                int[] expected = new int[n];
                for (int i = 0; i < n; i++) {
                    expected[i] = i / size + 1;
                }
                assertThat(n + " pipelines, " + size + " at a time", batches("abcdefghijk".substring(0, n), size),
                        is(Arrays.toString(expected)));
            }
        }
    }

    @Test
    void oneThatRunsAloneFirstHasTheFirstBatchToItself() {
        assertThat(batches("Xabcde", 2), is("[1, 2, 2, 3, 3, 4]"));
    }

    @Test
    void oneThatRunsAloneInTheMiddleClosesTheBatchBeforeIt() {
        assertThat(batches("abcXde", 2), is("[1, 1, 2, 3, 4, 4]"));
        assertThat("a full batch before it is closed already", batches("abXcd", 2), is("[1, 1, 2, 3, 3]"));
    }

    @Test
    void oneThatRunsAloneLastHasTheLastBatchToItself() {
        assertThat(batches("abcdeX", 4), is("[1, 1, 1, 1, 2, 3]"));
        assertThat(batches("abX", 4), is("[1, 1, 2]"));
    }

    @Test
    void twoThatRunAloneSideBySideGetABatchEach() {
        assertThat(batches("aXYb", 3), is("[1, 2, 3, 4]"));
        assertThat(batches("XYZ", 4), is("[1, 2, 3]"));
    }

    @Test
    void theEstatesBoardInfrastructureAloneThenFourAtATimeAndTheControllerLast() {
        // terminator, Nexus, GitLab, FreeIPA, six other deploys, Jenkins
        assertThat(batches("TNGFabcdefJ", 4), is("[1, 2, 3, 4, 5, 5, 5, 5, 6, 6, 7]"));
    }

    @Test
    void aSizeBelowOneCountsAsOne() {
        assertThat(batches("abXc", 0), is("[1, 2, 3, 4]"));
    }
}
