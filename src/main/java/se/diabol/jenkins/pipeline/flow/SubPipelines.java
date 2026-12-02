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

import hudson.model.AbstractBuild;
import hudson.model.AbstractProject;
import hudson.model.Job;
import hudson.model.Run;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import se.diabol.jenkins.pipeline.PipelineException;
import se.diabol.jenkins.pipeline.SubPipelineAction;
import se.diabol.jenkins.pipeline.freestyle.TriggeredRuns;
import se.diabol.jenkins.pipeline.model.Pipeline;
import se.diabol.jenkins.pipeline.model.Stage;
import se.diabol.jenkins.pipeline.model.Status;
import se.diabol.jenkins.pipeline.model.StatusType;
import se.diabol.jenkins.pipeline.model.SubPipeline;
import se.diabol.jenkins.pipeline.model.Task;
import se.diabol.jenkins.pipeline.model.ViewSettings;
import se.diabol.jenkins.pipeline.source.ComponentSource;

/**
 * The run of a Pipeline job with each stage opening into its sub-pipeline, for a view that shows the runs a stage
 * started under the stage instead of after it. A stage's builds are the runs its steps started; its sub-pipeline is,
 * in order:
 * <ol>
 *     <li>the pipeline a {@link SubPipelineAction} on one of them names, the instance of its first job's build as a
 *     component of that job shows it, with the runs that build started inline;</li>
 *     <li>else the builds they started, found as the chain does and, for a build of a project, among its downstream
 *     projects by their upstream cause: one row each;</li>
 *     <li>else, when the stage started more than one run, those runs, one row each.</li>
 * </ol>
 * A stage with none of these has no sub-pipeline.
 */
final class SubPipelines {

    private SubPipelines() {
    }

    /** The run's own stages, each with the sub-pipeline of the runs it started. */
    static Pipeline of(WorkflowRun run, Pipeline own, ViewSettings settings) {
        Map<String, List<Run<?, ?>>> started = new LinkedHashMap<>();
        for (DownstreamRuns.Started entry : DownstreamRuns.of(run)) {
            Run<?, ?> build = buildOf(entry);
            if (build != null) {
                String stage = FlowChain.stageIdOf(run, own.stages(), entry.flowNodeId());
                started.computeIfAbsent(stage, id -> new ArrayList<>()).add(build);
            }
        }
        if (started.isEmpty()) {
            return own;
        }
        List<Stage> stages = new ArrayList<>(own.stages().size());
        for (Stage stage : own.stages()) {
            List<Run<?, ?>> builds = started.get(stage.id());
            SubPipeline sub = builds == null ? null : of(builds, settings);
            stages.add(sub == null ? stage : stage.withSubPipeline(sub));
        }
        return own.withStages(stages, own.totalBuildTime());
    }

    /** The sub-pipeline of a stage's builds, or null when they have none. */
    static SubPipeline of(List<Run<?, ?>> builds, ViewSettings settings) {
        Run<?, ?> first = builds.get(0);
        for (Run<?, ?> build : builds) {
            SubPipelineAction action = build.getAction(SubPipelineAction.class);
            Pipeline named = action == null ? null : named(action, settings);
            if (named != null) {
                return new SubPipeline(build.getFullDisplayName(), build.getUrl(), named, List.of(), lanesOf(named));
            }
        }
        List<Task> rows = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Run<?, ?> build : builds) {
            for (DownstreamRuns.Started entry : startedBy(build)) {
                Task row = rowOf(entry, seen);
                if (row != null) {
                    rows.add(row);
                }
            }
        }
        if (rows.isEmpty() && builds.size() > 1) {
            for (Run<?, ?> build : builds) {
                rows.add(named(FlowChain.buildTask(build), build.getFullDisplayName()));
            }
        }
        if (rows.isEmpty()) {
            return null;
        }
        List<Status> lanes = new ArrayList<>(rows.size());
        for (Task row : rows) {
            lanes.add(row.status());
        }
        return new SubPipeline(first.getFullDisplayName(), first.getUrl(), null, rows, lanes);
    }

    /**
     * The instance the action names, with the runs it started inline, as a component of its first job shows it; null
     * when the job or the build is gone, or no source can show it.
     */
    private static Pipeline named(SubPipelineAction action, ViewSettings settings) {
        Job<?, ?> job = FlowChain.jobNamed(action.getJob());
        if (job == null) {
            return null;
        }
        try {
            Pipeline instance = ComponentSource.forJob(job).instance(job, null, action.getBuild(),
                    settings.withSubPipelines(false));
            return instance == null || instance.stages().isEmpty() ? null : instance;
        } catch (PipelineException e) {
            return null;
        }
    }

    /**
     * The builds the build started: the ones every integration reports and, for a build of a project, the builds of
     * its downstream projects whose upstream cause points at it.
     */
    private static List<DownstreamRuns.Started> startedBy(Run<?, ?> build) {
        List<DownstreamRuns.Started> result = new ArrayList<>(DownstreamRuns.of(build));
        if (build instanceof AbstractBuild<?, ?> freestyle) {
            for (AbstractProject<?, ?> project : freestyle.getProject().getDownstreamProjects()) {
                result.addAll(TriggeredRuns.runsOf(project, build));
            }
        }
        return result;
    }

    /** A started build as one row: its own task, or a queued one while it waits; null for one seen or gone. */
    private static Task rowOf(DownstreamRuns.Started entry, Set<String> seen) {
        if (!seen.add(entry.jobFullName() + "#" + entry.buildNumber())) {
            return null;
        }
        Job<?, ?> job = FlowChain.jobNamed(entry.jobFullName());
        if (job == null) {
            return null;
        }
        if (entry.buildNumber() == null) {
            return named(FlowChain.queuedTask(job), job.getFullDisplayName());
        }
        Run<?, ?> build = job.getBuildByNumber(entry.buildNumber());
        return build == null ? null : named(FlowChain.buildTask(build), build.getFullDisplayName());
    }

    /**
     * The task under the build's full display name, which tells apart the builds of one job a stage started, and
     * with the build's id, which tells apart the rows.
     */
    private static Task named(Task task, String name) {
        String id = task.jobFullName() + "#" + (task.buildNumber() == null ? "queued" : task.buildNumber());
        return new Task(id, name, task.url(), task.jobFullName(), task.buildNumber(), task.status(),
                task.description(), task.rebuildable(), task.restart(), task.requiresInput(), task.inputUrl(),
                task.manual(), task.tests(), task.analysis(), task.promotions(), task.downstream());
    }

    private static Run<?, ?> buildOf(DownstreamRuns.Started entry) {
        if (entry.buildNumber() == null) {
            return null;
        }
        Job<?, ?> job = FlowChain.jobNamed(entry.jobFullName());
        return job == null ? null : job.getBuildByNumber(entry.buildNumber());
    }

    /** One status per row of the pipeline's grid: the most telling of its tasks'. */
    static List<Status> lanesOf(Pipeline pipeline) {
        List<Status> lanes = new ArrayList<>();
        for (Stage stage : pipeline.stages()) {
            while (lanes.size() <= stage.row()) {
                lanes.add(null);
            }
            for (Task task : stage.tasks()) {
                Status current = lanes.get(stage.row());
                if (current == null || rank(task.status().type()) > rank(current.type())) {
                    lanes.set(stage.row(), task.status());
                }
            }
        }
        lanes.replaceAll(status -> status == null ? Status.idle() : status);
        return lanes;
    }

    /** What a lane's dot shows first: a failure, then what is going on, then success. */
    private static int rank(StatusType type) {
        return switch (type) {
            case FAILED -> 7;
            case CANCELLED -> 6;
            case UNSTABLE -> 5;
            case PAUSED_PENDING_INPUT -> 4;
            case RUNNING -> 3;
            case QUEUED -> 2;
            case SUCCESS -> 1;
            default -> 0;
        };
    }
}
