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
import static se.diabol.jenkins.pipeline.PageTestSupport.texts;
import static se.diabol.jenkins.pipeline.PageTestSupport.view;
import static se.diabol.jenkins.pipeline.PageTestSupport.waitFor;

import java.util.List;
import org.htmlunit.html.DomElement;
import org.htmlunit.html.HtmlPage;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** A stage of a Pipeline view opened into its sub-pipeline on the page. */
@WithJenkins
class SubPipelinePageTest {

    private static WorkflowJob flow(JenkinsRule jenkins, String name, String... script) throws Exception {
        WorkflowJob job = jenkins.getInstance().createProject(WorkflowJob.class, name);
        job.setDefinition(new CpsFlowDefinition(String.join("\n", script), true));
        return job;
    }

    @Test
    void clickingAStageOpensItsSubPipelineUnderTheStagesAndClickingAgainClosesIt(JenkinsRule jenkins)
            throws Exception {
        flow(jenkins, "target-a", "echo 'a'");
        flow(jenkins, "target-b", "echo 'b'");
        flow(jenkins, "pull", "build 'target-a'", "build 'target-b'");
        flow(jenkins, "run", "stage('Pull') { build 'pull' }", "stage('Report') { echo 'done' }");
        jenkins.buildAndAssertSuccess(jenkins.getInstance().getItemByFullName("run", WorkflowJob.class));
        DeliveryPipelineView view = view(jenkins, "Run", "run");
        view.setShowSubPipelines(true);
        try (JenkinsRule.WebClient client = jsClient(jenkins)) {
            HtmlPage page = render(jenkins, client, view.getViewUrl());
            assertThat("the started runs are not drawn after their stage", page.querySelectorAll(".stage").size(), is(2));
            assertThat(page.querySelectorAll(".stage_Pull .lane-dot").size(), is(2));
            assertThat(page.querySelector(".stage_Report .stage-lanes"), nullValue());
            assertThat(page.querySelector(".sub-pipeline"), nullValue());

            DomElement pull = page.querySelector(".stage_Pull");
            pull.click();
            waitFor(() -> page.querySelector(".sub-pipeline") != null);
            assertThat(texts(page, ".sub-pipeline-stage"), contains("Pull"));
            assertThat(texts(page, ".sub-pipeline .taskname"), contains("target-a #1", "target-b #1"));
            assertThat(((DomElement) page.querySelector(".stage_Pull")).getAttribute("aria-expanded"), is("true"));

            ((DomElement) page.querySelector(".stage_Pull")).click();
            waitFor(() -> page.querySelector(".sub-pipeline") == null);
            assertThat(page.querySelector(".sub-pipeline"), nullValue());
        }
    }

    @Test
    void theSubPipelineAnActionNamesIsDrawnAsItsComponentWould(JenkinsRule jenkins) throws Exception {
        jenkins.createFreeStyleProject("relay-head");
        jenkins.buildAndAssertSuccess(jenkins.getInstance().getItemByFullName("relay-head",
                hudson.model.FreeStyleProject.class));
        flow(jenkins, "backup", "subPipeline job: 'relay-head', build: 1");
        flow(jenkins, "run", "stage('Backup') { build 'backup' }");
        jenkins.buildAndAssertSuccess(jenkins.getInstance().getItemByFullName("run", WorkflowJob.class));
        DeliveryPipelineView view = view(jenkins, "Run", "run");
        view.setShowSubPipelines(true);
        try (JenkinsRule.WebClient client = jsClient(jenkins)) {
            HtmlPage page = render(jenkins, client, view.getViewUrl());
            ((DomElement) page.querySelector(".stage_Backup")).click();
            waitFor(() -> page.querySelector(".sub-pipeline section.pipeline") != null);
            List<String> titles = texts(page, ".sub-pipeline-title a");
            assertThat(titles, contains("backup #1"));
            assertThat(texts(page, ".sub-pipeline .stage-name"), contains("relay-head"));
        }
    }
}
