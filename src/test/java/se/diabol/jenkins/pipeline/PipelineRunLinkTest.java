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
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static se.diabol.jenkins.pipeline.PageTestSupport.body;
import static se.diabol.jenkins.pipeline.PageTestSupport.jsClient;
import static se.diabol.jenkins.pipeline.PageTestSupport.render;
import static se.diabol.jenkins.pipeline.PageTestSupport.staticClient;
import static se.diabol.jenkins.pipeline.PageTestSupport.texts;
import static se.diabol.jenkins.pipeline.PageTestSupport.waitFor;

import hudson.model.FreeStyleProject;
import java.util.List;
import org.htmlunit.html.DomElement;
import org.htmlunit.html.HtmlPage;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** {@code ?component=N&run=B} opens the view on one pipeline run, and each run's heading links to itself, #149. */
@WithJenkins
class PipelineRunLinkTest {

    private JenkinsRule jenkins;
    private DeliveryPipelineView view;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        jenkins = rule;
        FreeStyleProject build = jenkins.createFreeStyleProject("build");
        for (int i = 0; i < 3; i++) {
            jenkins.buildAndAssertSuccess(build);
        }
        WorkflowJob flow = jenkins.getInstance().createProject(WorkflowJob.class, "flow");
        flow.setDefinition(new CpsFlowDefinition("stage('Build') { echo 'hi' }", true));
        for (int i = 0; i < 3; i++) {
            jenkins.buildAndAssertSuccess(flow);
        }
        view = new DeliveryPipelineView("Runs");
        view.setComponentSpecs(List.of(new DeliveryPipelineView.ComponentSpec("Chain", "build", null, false),
                new DeliveryPipelineView.ComponentSpec("Flow", "flow", null, false)));
        view.setNoOfPipelines(1);
        view.setPagingEnabled(true);
        jenkins.getInstance().addView(view);
    }

    @Test
    void theApiAnswersWithOnlyTheNamedRunEvenWhenNewerRunsPushedItOffTheFirstPage() throws Exception {
        try (JenkinsRule.WebClient client = staticClient(jenkins)) {
            String all = body(jenkins, client, view.getViewUrl() + "api/json");
            assertThat(all, containsString("\"name\":\"Flow\""));
            assertThat("only the newest run is on the first page", all, not(containsString("\"buildNumber\":1,")));
            String chain = body(jenkins, client, view.getViewUrl() + "api/json?component=1&run=1");
            assertThat(chain, containsString("\"name\":\"Chain\""));
            assertThat(chain, not(containsString("\"name\":\"Flow\"")));
            assertThat(chain, containsString("\"id\":\"build#1\""));
            assertThat(chain, not(containsString("\"id\":\"build#3\"")));
            String flow = body(jenkins, client, view.getViewUrl() + "api/json?component=2&run=2");
            assertThat(flow, containsString("\"id\":\"flow#2\""));
            assertThat(flow, not(containsString("\"name\":\"Chain\"")));
            assertThat(body(jenkins, client, view.getViewUrl() + "api/json?component=1&run=99"),
                    containsString("No run #99 of build"));
        }
    }

    @Test
    void theModelHonoursTheRunToo() {
        assertThat(view.resolveRun(2, 1).stream().map(c -> c.pipelines().get(0).id()).toList(), contains("flow#1"));
        assertThat(view.resolveRun(3, 1).get(0).error(), containsString("no pipeline 3"));
    }

    @Test
    void eachRunLinksToItselfAndTheLinkOpensOnlyThatRun() throws Exception {
        try (JenkinsRule.WebClient client = jsClient(jenkins)) {
            HtmlPage page = render(jenkins, client, view.getViewUrl());
            List<String> links = new java.util.ArrayList<>();
            for (org.htmlunit.html.DomNode node : page.querySelectorAll(".pipeline-link")) {
                DomElement link = (DomElement) node;
                links.add(link.getAttribute("href"));
            }
            assertThat(links.size(), is(2));
            assertThat(links.get(0), endsWith(view.getViewUrl() + "?component=1&run=3"));
            assertThat(links.get(1), endsWith(view.getViewUrl() + "?component=2&run=3"));

            HtmlPage single = render(jenkins, client, view.getViewUrl() + "?component=1&run=1");
            waitFor(() -> single.querySelectorAll(".pipeline-heading").size() == 1);
            assertThat(texts(single, ".pipeline-title"), contains("Chain"));
            assertThat(texts(single, ".pipeline-heading").get(0), containsString("#1"));
            assertThat(single.querySelector(".dpp-message").asNormalizedText(), containsString("Showing one run"));
            assertThat(single.querySelector(".pagination"), org.hamcrest.Matchers.nullValue());
        }
    }
}
