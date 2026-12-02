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

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.model.Run;
import java.util.Set;
import org.jenkinsci.plugins.workflow.steps.Step;
import org.jenkinsci.plugins.workflow.steps.StepContext;
import org.jenkinsci.plugins.workflow.steps.StepDescriptor;
import org.jenkinsci.plugins.workflow.steps.StepExecution;
import org.jenkinsci.plugins.workflow.steps.SynchronousStepExecution;
import org.kohsuke.stapler.DataBoundConstructor;
import se.diabol.jenkins.pipeline.SubPipelineAction;

/**
 * Names the sub-pipeline of the run, {@code subPipeline job: 'relay', build: 12}: a view that opens stages into their
 * sub-pipelines draws that build's pipeline under the stage that started this run.
 */
public class SubPipelineStep extends Step {

    private final String job;
    private final int build;

    @DataBoundConstructor
    public SubPipelineStep(String job, int build) {
        if (job == null || job.isBlank()) {
            throw new IllegalArgumentException("The subPipeline step needs the full name of the first job");
        }
        this.job = job;
        this.build = build;
    }

    public String getJob() {
        return job;
    }

    public int getBuild() {
        return build;
    }

    @Override
    public StepExecution start(StepContext context) {
        return new Execution(context, job, build);
    }

    private static final class Execution extends SynchronousStepExecution<Void> {

        private static final long serialVersionUID = 1L;

        private final String job;
        private final int build;

        Execution(StepContext context, String job, int build) {
            super(context);
            this.job = job;
            this.build = build;
        }

        @Override
        protected Void run() throws Exception {
            SubPipelineAction.attach(getContext().get(Run.class), new SubPipelineAction(job, build));
            return null;
        }
    }

    @Extension
    public static final class DescriptorImpl extends StepDescriptor {

        @Override
        public String getFunctionName() {
            return "subPipeline";
        }

        @NonNull
        @Override
        public String getDisplayName() {
            return "Name the sub-pipeline of the run for the Delivery Pipeline view";
        }

        @Override
        public Set<? extends Class<?>> getRequiredContext() {
            return Set.of(Run.class);
        }
    }
}
