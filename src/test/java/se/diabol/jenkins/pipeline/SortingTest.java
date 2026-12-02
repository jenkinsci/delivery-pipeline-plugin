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
package se.diabol.jenkins.pipeline;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;

import java.util.ArrayList;
import java.util.List;
import org.htmlunit.html.HtmlForm;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import se.diabol.jenkins.pipeline.model.Component;

@WithJenkins
class SortingTest {

    @Test
    void nameDescendingHasItsOwnIdAndIsFoundByIt() {
        assertThat(Sorting.fromId("se.diabol.jenkins.pipeline.sort.NameDescendingComparator"),
                is(Sorting.NAME_DESCENDING));
        assertThat(Sorting.fromId("name_descending"), is(Sorting.NAME_DESCENDING));
    }

    @Test
    void aViewSortedByNameDescendingListsItsComponentsZToA(JenkinsRule jenkins) throws Exception {
        DeliveryPipelineView view = viewOf(jenkins, "V_1", "v_3", "V_2");
        view.setSorting(Sorting.NAME_DESCENDING.getId());
        assertThat(names(view.getComponents()), contains("v_3", "V_2", "V_1"));
        view.setSorting(Sorting.NAME.getId());
        assertThat(names(view.getComponents()), contains("V_1", "V_2", "v_3"));
    }

    @Test
    void nameDescendingSurvivesTheConfigureForm(JenkinsRule jenkins) throws Exception {
        DeliveryPipelineView view = viewOf(jenkins, "A", "B");
        view.setSorting(Sorting.NAME_DESCENDING.getId());
        try (JenkinsRule.WebClient client = jenkins.createWebClient()) {
            HtmlForm form = client.getPage(view, "configure").getFormByName("viewConfig");
            jenkins.submit(form);
        }
        DeliveryPipelineView saved = (DeliveryPipelineView) jenkins.getInstance().getView("Sorted");
        assertThat(saved.getSorting(), is(Sorting.NAME_DESCENDING.getId()));
        assertThat(names(saved.getComponents()), contains("B", "A"));
    }

    private static DeliveryPipelineView viewOf(JenkinsRule jenkins, String... names) throws Exception {
        List<DeliveryPipelineView.ComponentSpec> specs = new ArrayList<>();
        for (String name : names) {
            jenkins.createFreeStyleProject("job-" + name);
            specs.add(new DeliveryPipelineView.ComponentSpec(name, "job-" + name, null, false));
        }
        DeliveryPipelineView view = new DeliveryPipelineView("Sorted");
        view.setComponentSpecs(specs);
        jenkins.getInstance().addView(view);
        return view;
    }

    private static List<String> names(List<Component> components) {
        return components.stream().map(Component::name).toList();
    }
}
