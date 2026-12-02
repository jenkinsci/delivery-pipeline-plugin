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

import hudson.model.InvisibleAction;
import hudson.model.Run;
import java.util.Objects;

/**
 * Names the sub-pipeline of a build: the build of a first job that starts the work the build hands on, which a view
 * that opens stages into their sub-pipelines draws, as a component of that job would draw it, under the stage that
 * holds the build. Without one, the view shows the builds the build started, one row each.
 *
 * <p>Add it to a build from a plugin or a script ({@code run.addAction(new SubPipelineAction("relay", 12))}), or from a
 * Pipeline with the {@code subPipeline} step. A build carries at most one: adding another replaces it.
 */
public final class SubPipelineAction extends InvisibleAction {

    private final String job;
    private final int build;

    /**
     * @param job the full name of the sub-pipeline's first job
     * @param build the number of the build of that job that starts the sub-pipeline
     */
    public SubPipelineAction(String job, int build) {
        if (job == null || job.isBlank()) {
            throw new IllegalArgumentException("A sub-pipeline needs the full name of its first job");
        }
        this.job = job.trim();
        this.build = build;
    }

    /** Names the given build as the sub-pipeline. */
    public SubPipelineAction(Run<?, ?> build) {
        this(build.getParent().getFullName(), build.getNumber());
    }

    /** The full name of the sub-pipeline's first job. */
    public String getJob() {
        return job;
    }

    /** The number of the build of the first job that starts the sub-pipeline. */
    public int getBuild() {
        return build;
    }

    /** Names the sub-pipeline of the build, replacing any it named before. */
    public static void attach(Run<?, ?> run, SubPipelineAction action) throws java.io.IOException {
        run.replaceAction(action);
        run.save();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof SubPipelineAction that && build == that.build && job.equals(that.job);
    }

    @Override
    public int hashCode() {
        return Objects.hash(job, build);
    }

    @Override
    public String toString() {
        return "SubPipelineAction[" + job + " #" + build + "]";
    }
}
