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
package se.diabol.jenkins.pipeline.flow;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

import hudson.model.FreeStyleProject;
import hudson.model.Result;
import hudson.tasks.BuildTrigger;
import java.util.ArrayList;
import java.util.List;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import se.diabol.jenkins.pipeline.SubPipelineAction;
import se.diabol.jenkins.pipeline.model.Pipeline;
import se.diabol.jenkins.pipeline.model.Stage;
import se.diabol.jenkins.pipeline.model.StatusType;
import se.diabol.jenkins.pipeline.model.SubPipeline;
import se.diabol.jenkins.pipeline.model.Task;
import se.diabol.jenkins.pipeline.model.ViewSettings;

/** A stage of a Pipeline run opened into its sub-pipeline: the one an action names, or the builds it started. */
@WithJenkins
class SubPipelinesTest {

    private JenkinsRule jenkins;

    @BeforeEach
    void setUp(JenkinsRule rule) {
        jenkins = rule;
    }

    private static ViewSettings settings(boolean subPipelines) {
        return new ViewSettings(1, 1, 5, false, false, false, false, false, false, false, false, false, false, false,
                false, false, subPipelines);
    }

    private WorkflowJob flow(String name, String... script) throws Exception {
        WorkflowJob job = jenkins.getInstance().createProject(WorkflowJob.class, name);
        job.setDefinition(new CpsFlowDefinition(String.join("\n", script), true));
        return job;
    }

    private Pipeline instance(WorkflowJob job, WorkflowRun run, boolean subPipelines) {
        return new FlowComponentSource().instance(job, null, run.getNumber(), settings(subPipelines));
    }

    private static Stage stageNamed(Pipeline pipeline, String name) {
        for (Stage stage : pipeline.stages()) {
            if (stage.name().equals(name)) {
                return stage;
            }
        }
        throw new AssertionError("No stage " + name + " in " + pipeline.stages());
    }

    private static List<String> names(List<Task> tasks) {
        List<String> result = new ArrayList<>();
        for (Task task : tasks) {
            result.add(task.name());
        }
        return result;
    }

    @Test
    void aStageOpensIntoThePipelineTheActionOnItsBuildNames() throws Exception {
        FreeStyleProject head = jenkins.createFreeStyleProject("relay-head");
        FreeStyleProject tail = jenkins.createFreeStyleProject("relay-tail");
        head.getPublishersList().add(new BuildTrigger("relay-tail", Result.SUCCESS));
        jenkins.getInstance().rebuildDependencyGraph();
        jenkins.buildAndAssertSuccess(head);
        jenkins.waitUntilNoActivity();
        assertThat(tail.getLastBuild().getNumber(), is(1));
        flow("backup", "subPipeline job: 'relay-head', build: 1");
        WorkflowJob run = flow("run",
                "stage('Backup') { build 'backup' }",
                "stage('Report') { echo 'done' }");
        WorkflowRun night = jenkins.buildAndAssertSuccess(run);

        Pipeline pipeline = instance(run, night, true);

        assertThat(pipeline.stages(), hasSize(2));
        SubPipeline sub = stageNamed(pipeline, "Backup").subPipeline();
        assertThat(sub.source(), is("action"));
        assertThat(sub.build(), is("backup #1"));
        assertThat(sub.pipeline().jobFullName(), is("relay-head"));
        assertThat(sub.pipeline().buildNumber(), is(1));
        assertThat(sub.pipeline().stages(), hasSize(2));
        assertThat(sub.rows(), hasSize(0));
        assertThat(sub.lanes(), hasSize(1));
        assertThat(sub.lanes().get(0).type(), is(StatusType.SUCCESS));
        assertThat(stageNamed(pipeline, "Report").subPipeline(), nullValue());
        WorkflowRun backup = jenkins.getInstance().getItemByFullName("backup", WorkflowJob.class).getLastBuild();
        assertThat(backup.getAction(SubPipelineAction.class), is(new SubPipelineAction("relay-head", 1)));
    }

    @Test
    void withoutAnActionAStageOpensIntoTheBuildsItsBuildStartedOneRowEach() throws Exception {
        flow("target-a", "echo 'a'");
        flow("target-b", "echo 'b'");
        flow("pull", "build 'target-a'", "build 'target-b'");
        FreeStyleProject host = jenkins.createFreeStyleProject("host_eq11");
        FreeStyleProject detect = jenkins.createFreeStyleProject("detect");
        detect.getPublishersList().add(new BuildTrigger("host_eq11", Result.SUCCESS));
        jenkins.getInstance().rebuildDependencyGraph();
        WorkflowJob run = flow("run",
                "stage('Pull') { build 'pull' }",
                "stage('Detect') { build 'detect' }");
        WorkflowRun night = jenkins.buildAndAssertSuccess(run);
        jenkins.waitUntilNoActivity();
        assertThat(host.getLastBuild().getNumber(), is(1));

        Pipeline pipeline = instance(run, night, true);

        assertThat(pipeline.stages(), hasSize(2));
        SubPipeline pull = stageNamed(pipeline, "Pull").subPipeline();
        assertThat(pull.source(), is("started"));
        assertThat(pull.pipeline(), nullValue());
        assertThat(names(pull.rows()), containsInAnyOrder("target-a #1", "target-b #1"));
        assertThat(pull.lanes(), hasSize(2));
        SubPipeline detected = stageNamed(pipeline, "Detect").subPipeline();
        assertThat(names(detected.rows()), contains("host_eq11 #1"));
        assertThat(detected.rows().get(0).status().type(), is(StatusType.SUCCESS));
    }

    @Test
    void withoutTheSettingTheStartedRunsFollowTheirStagesAsBefore() throws Exception {
        flow("target-a", "echo 'a'");
        flow("pull", "build 'target-a'");
        WorkflowJob run = flow("run", "stage('Pull') { build 'pull' }");
        WorkflowRun night = jenkins.buildAndAssertSuccess(run);

        Pipeline pipeline = instance(run, night, false);

        assertThat(pipeline.stages().size() > 1, is(true));
        for (Stage stage : pipeline.stages()) {
            assertThat(stage.subPipeline(), nullValue());
        }
    }
}
