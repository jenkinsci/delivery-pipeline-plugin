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
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static se.diabol.jenkins.pipeline.PageTestSupport.body;
import static se.diabol.jenkins.pipeline.PageTestSupport.jsClient;
import static se.diabol.jenkins.pipeline.PageTestSupport.render;
import static se.diabol.jenkins.pipeline.PageTestSupport.texts;
import static se.diabol.jenkins.pipeline.PageTestSupport.view;
import static se.diabol.jenkins.pipeline.PageTestSupport.waitFor;

import hudson.model.FreeStyleProject;
import hudson.model.Label;
import hudson.model.Queue;
import hudson.slaves.DumbSlave;
import hudson.slaves.JNLPLauncher;
import org.htmlunit.html.DomElement;
import org.htmlunit.html.HtmlPage;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** A build held in the queue, here by a label whose only agent is offline, says why it waits, and for how long. */
@WithJenkins
class QueuedReasonPageTest {

    private static final String LABEL = "maintenance";

    private JenkinsRule jenkins;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        jenkins = rule;
        // an inbound agent that never connects: the label has a node, and the node is offline
        DumbSlave agent = new DumbSlave("window", jenkins.createTmpDir().getPath(), new JNLPLauncher());
        agent.setLabelString(LABEL);
        jenkins.getInstance().addNode(agent);
    }

    @Test
    void queuedFreestyleBuildShowsTheQueuesReason() throws Exception {
        FreeStyleProject project = jenkins.createFreeStyleProject("held");
        project.setAssignedLabel(Label.get(LABEL));
        project.scheduleBuild2(0);
        try {
            Queue.Item item = waitForReason(project);
            DeliveryPipelineView view = view(jenkins, "Held", "held");
            try (JenkinsRule.WebClient client = jsClient(jenkins)) {
                assertThat(body(jenkins, client, view.getViewUrl() + "api/json"), containsString("\"why\":\""));
                HtmlPage page = render(jenkins, client, view.getViewUrl());
                assertQueuedWithReason(page, item.getWhy());
            }
        } finally {
            jenkins.getInstance().getQueue().cancel(project);
        }
    }

    @Test
    void stageWaitingForAnExecutorIsQueuedWithTheQueuesReason() throws Exception {
        WorkflowJob flow = jenkins.getInstance().createProject(WorkflowJob.class, "window");
        flow.setDefinition(new CpsFlowDefinition(String.join("\n",
                "stage('Prepare') { echo 'ready' }",
                "stage('Apply') { node('" + LABEL + "') { echo 'applied' } }"), true));
        WorkflowRun run = flow.scheduleBuild2(0).waitForStart();
        try {
            Queue.Item item = waitForReason(run);
            DeliveryPipelineView view = view(jenkins, "Window", "window");
            try (JenkinsRule.WebClient client = jsClient(jenkins)) {
                HtmlPage page = render(jenkins, client, view.getViewUrl());
                assertThat(texts(page, ".stage-task.QUEUED .taskname"), contains("Apply"));
                assertThat("the stage waiting for an executor is not shown running",
                        page.querySelectorAll(".stage-task.RUNNING").size(), is(0));
                assertQueuedWithReason(page, item.getWhy());
            }
        } finally {
            run.doKill();
            jenkins.waitForCompletion(run);
        }
    }

    @Test
    void runWaitingForAnExecutorBeforeItsStagesIsQueuedWithTheQueuesReason() throws Exception {
        WorkflowJob flow = jenkins.getInstance().createProject(WorkflowJob.class, "agent");
        flow.setDefinition(new CpsFlowDefinition("node { stage('Apply') { echo 'applied' } }", true));
        jenkins.buildAndAssertSuccess(flow);
        // as a Declarative Pipeline's top-level agent does, the node is allocated before any stage starts
        flow.setDefinition(new CpsFlowDefinition("node('" + LABEL + "') { stage('Apply') { echo 'applied' } }", true));
        WorkflowRun run = flow.scheduleBuild2(0).waitForStart();
        try {
            Queue.Item item = waitForReason(run);
            DeliveryPipelineView view = view(jenkins, "Agent", "agent");
            try (JenkinsRule.WebClient client = jsClient(jenkins)) {
                HtmlPage page = render(jenkins, client, view.getViewUrl());
                assertThat(texts(page, ".stage-task.QUEUED .taskname"), contains("Starting"));
                assertQueuedWithReason(page, item.getWhy());
            }
        } finally {
            run.doKill();
            jenkins.waitForCompletion(run);
        }
    }

    private static void assertQueuedWithReason(HtmlPage page, String why) {
        DomElement task = page.querySelector(".stage-task.QUEUED");
        assertThat("a task is shown queued", task, notNullValue());
        assertThat(texts(page, ".stage-task.QUEUED .task-why"), contains(why));
        assertThat("its duration is how long it has waited",
                task.querySelector(".duration").asNormalizedText(), containsString("sec"));
    }

    /** The queue item of the task once the queue has seen that its label is offline. */
    private Queue.Item waitForReason(Queue.Task task) throws InterruptedException {
        Queue queue = jenkins.getInstance().getQueue();
        waitFor(() -> {
            queue.maintain();
            Queue.Item item = queue.getItem(task);
            return item != null && item.getWhy() != null && item.getWhy().contains("offline");
        });
        Queue.Item item = queue.getItem(task);
        assertThat(item, notNullValue());
        assertThat(item.getWhy(), containsString("offline"));
        return item;
    }

    /** The queue item of the run's {@code node} step once the queue has seen that its label is offline. */
    private Queue.Item waitForReason(WorkflowRun run) throws InterruptedException {
        Queue queue = jenkins.getInstance().getQueue();
        waitFor(() -> waiting(queue, run) != null);
        Queue.Item item = waiting(queue, run);
        assertThat("the node step waits in the queue for the offline label", item, notNullValue());
        return item;
    }

    private static Queue.Item waiting(Queue queue, WorkflowRun run) {
        queue.maintain();
        for (Queue.Item item : queue.getItems()) {
            if (item.task.getOwnerExecutable() == run && item.getWhy() != null && item.getWhy().contains("offline")) {
                return item;
            }
        }
        return null;
    }
}
