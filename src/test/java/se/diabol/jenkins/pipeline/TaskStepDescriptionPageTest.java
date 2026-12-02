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
import static org.hamcrest.Matchers.nullValue;
import static se.diabol.jenkins.pipeline.PageTestSupport.jsClient;
import static se.diabol.jenkins.pipeline.PageTestSupport.render;
import static se.diabol.jenkins.pipeline.PageTestSupport.taskNames;
import static se.diabol.jenkins.pipeline.PageTestSupport.view;

import org.htmlunit.html.DomElement;
import org.htmlunit.html.HtmlPage;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** The optional description of the deprecated {@code task} step (JENKINS-61682), as the view renders it. */
@WithJenkins
class TaskStepDescriptionPageTest {

    private JenkinsRule jenkins;

    @BeforeEach
    void setUp(JenkinsRule rule) {
        jenkins = rule;
    }

    @Test
    void namedFormWithADescriptionShowsItOnTheTask() throws Exception {
        WorkflowJob flow = jenkins.getInstance().createProject(WorkflowJob.class, "described");
        flow.setDefinition(new CpsFlowDefinition("node { stage('Build') { "
                + "task(name: 'AA', description: 'foo <b>bar</b>') { echo 'a' }; task('BB') { echo 'b' } } }", true));
        jenkins.buildAndAssertSuccess(flow);
        DeliveryPipelineView view = view(jenkins, "Described", "described");
        view.setShowDescription(true);
        try (JenkinsRule.WebClient client = jsClient(jenkins)) {
            HtmlPage page = render(jenkins, client, view.getViewUrl());
            assertThat(taskNames(page), contains("AA", "BB"));
            assertThat("only the described task has a description",
                    page.querySelectorAll(".task-description").size(), is(1));
            DomElement description = page.querySelector(".task-description");
            assertThat("the description goes through the markup formatter, which escapes markup by default",
                    description.asNormalizedText(), is("foo <b>bar</b>"));
            assertThat(description.querySelectorAll("b").size(), is(0));
            DomElement task = ((DomElement) description.getParentNode().getParentNode()).getPreviousElementSibling();
            assertThat("the description follows task AA", task.querySelector(".taskname").asNormalizedText(),
                    is("AA"));
        }
    }

    @Test
    void descriptionIsHiddenWhenTheViewDoesNotShowDescriptions() throws Exception {
        WorkflowJob flow = jenkins.getInstance().createProject(WorkflowJob.class, "hidden");
        flow.setDefinition(new CpsFlowDefinition(
                "node { stage('Build') { task(name: 'AA', description: 'foo') { echo 'a' } } }", true));
        jenkins.buildAndAssertSuccess(flow);
        DeliveryPipelineView view = view(jenkins, "Hidden", "hidden");
        try (JenkinsRule.WebClient client = jsClient(jenkins)) {
            HtmlPage page = render(jenkins, client, view.getViewUrl());
            assertThat(taskNames(page), contains("AA"));
            assertThat(page.querySelector(".task-description"), nullValue());
        }
    }

    @Test
    void positionalFormStillWorksWithoutADescription() throws Exception {
        WorkflowJob flow = jenkins.getInstance().createProject(WorkflowJob.class, "positional");
        flow.setDefinition(new CpsFlowDefinition(
                "node { stage('Build') { task('AA') { echo 'a' }; task(name: 'BB') { echo 'b' } } }", true));
        jenkins.buildAndAssertSuccess(flow);
        DeliveryPipelineView view = view(jenkins, "Positional", "positional");
        view.setShowDescription(true);
        try (JenkinsRule.WebClient client = jsClient(jenkins)) {
            HtmlPage page = render(jenkins, client, view.getViewUrl());
            assertThat(taskNames(page), contains("AA", "BB"));
            assertThat(page.querySelectorAll(".stage-task.SUCCESS").size(), is(2));
            assertThat(page.querySelector(".task-description"), nullValue());
        }
    }
}
