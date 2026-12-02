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
import hudson.model.InvisibleAction;
import hudson.model.TaskListener;
import java.util.Set;
import org.jenkinsci.plugins.workflow.actions.LabelAction;
import org.jenkinsci.plugins.workflow.actions.PersistentAction;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.steps.BodyExecution;
import org.jenkinsci.plugins.workflow.steps.BodyExecutionCallback;
import org.jenkinsci.plugins.workflow.steps.Step;
import org.jenkinsci.plugins.workflow.steps.StepContext;
import org.jenkinsci.plugins.workflow.steps.StepDescriptor;
import org.jenkinsci.plugins.workflow.steps.StepExecution;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;

/**
 * The {@code task} step of 1.x, kept so that Jenkinsfiles that still use it keep running. It runs its body, names
 * its block so that the view shows the block as a task of its stage, as 1.x did, and prints a reminder that a
 * nested {@code stage} does the same without this plugin. An optional {@code description}, as in
 * {@code task(name: 'Deploy', description: 'Deploys to staging') { ... }}, is shown on the task when the view's
 * <em>Show task descriptions</em> is on, through the markup formatter like any other task description.
 *
 * @deprecated since 1117; use a nested {@code stage} block instead.
 */
@Deprecated
public class TaskStep extends Step {

    private final String name;
    private String description;

    @DataBoundConstructor
    public TaskStep(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("The task step needs a name");
        }
        this.name = name;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    @DataBoundSetter
    public void setDescription(String description) {
        this.description = description == null || description.isBlank() ? null : description;
    }

    @Override
    public StepExecution start(StepContext context) {
        return new Execution(context, name, description);
    }

    /** The description of a task step's block, kept on the step's node for the view to show. */
    public static final class DescriptionAction extends InvisibleAction implements PersistentAction {

        private final String description;

        public DescriptionAction(String description) {
            this.description = description;
        }

        public String getDescription() {
            return description;
        }
    }

    private static final class Execution extends StepExecution {

        private static final long serialVersionUID = 1L;

        private final String name;
        private final String description;
        private BodyExecution body;

        Execution(StepContext context, String name, String description) {
            super(context);
            this.name = name;
            this.description = description;
        }

        @Override
        public boolean start() throws Exception {
            StepContext context = getContext();
            context.get(TaskListener.class).getLogger().println("[Delivery Pipeline] The task step is deprecated:"
                    + " replace task('" + name + "') with stage('" + name + "'), which the view shows the same way.");
            FlowNode node = context.get(FlowNode.class);
            if (node != null) {
                node.addAction(new LabelAction(name));
                if (description != null) {
                    node.addAction(new DescriptionAction(description));
                }
            }
            body = context.newBodyInvoker().withCallback(BodyExecutionCallback.wrap(context)).start();
            return false;
        }

        @Override
        public void stop(@NonNull Throwable cause) throws Exception {
            if (body != null) {
                body.cancel(cause);
            } else {
                getContext().onFailure(cause);
            }
        }
    }

    @Extension
    public static class DescriptorImpl extends StepDescriptor {

        @Override
        public String getFunctionName() {
            return "task";
        }

        @NonNull
        @Override
        public String getDisplayName() {
            return "Delivery Pipeline task (deprecated, use a nested stage)";
        }

        @Override
        public boolean takesImplicitBlockArgument() {
            return true;
        }

        @Override
        public boolean isAdvanced() {
            return true;
        }

        @Override
        public Set<? extends Class<?>> getRequiredContext() {
            return Set.of(TaskListener.class, FlowNode.class);
        }
    }
}
