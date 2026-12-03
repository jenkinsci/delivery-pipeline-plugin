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

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.model.AbstractBuild;
import hudson.model.AbstractProject;
import hudson.model.Api;
import hudson.model.AutoCompletionCandidates;
import hudson.model.Descriptor;
import hudson.model.Describable;
import hudson.model.Item;
import hudson.Functions;
import hudson.model.ItemGroup;
import hudson.model.Items;
import hudson.model.Job;
import hudson.model.Run;
import hudson.model.TopLevelItem;
import hudson.model.User;
import hudson.model.View;
import hudson.model.ViewDescriptor;
import hudson.model.ViewGroup;
import hudson.security.AccessControlled;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import jenkins.model.Jenkins;
import net.sf.json.JSONArray;
import net.sf.json.JSONObject;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.AncestorInPath;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.HttpResponse;
import org.kohsuke.stapler.HttpResponses;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.Stapler;
import org.kohsuke.stapler.StaplerRequest2;
import org.kohsuke.stapler.StaplerResponse2;
import org.kohsuke.stapler.export.Exported;
import org.kohsuke.stapler.interceptor.RequirePOST;
import org.springframework.security.access.AccessDeniedException;
import se.diabol.jenkins.pipeline.cache.ModelCache;
import se.diabol.jenkins.pipeline.consolidated.ConsolidatedComponent;
import se.diabol.jenkins.pipeline.consolidated.ConsolidatedRun;
import se.diabol.jenkins.pipeline.consolidated.ConsolidatedRuns;
import se.diabol.jenkins.pipeline.model.Component;
import se.diabol.jenkins.pipeline.model.Consolidated;
import se.diabol.jenkins.pipeline.model.JobRef;
import se.diabol.jenkins.pipeline.model.Parameter;
import se.diabol.jenkins.pipeline.model.ParameterField;
import se.diabol.jenkins.pipeline.model.Pipeline;
import se.diabol.jenkins.pipeline.model.Stage;
import se.diabol.jenkins.pipeline.model.ViewSettings;
import se.diabol.jenkins.pipeline.source.ComponentRequest;
import se.diabol.jenkins.pipeline.source.ComponentSource;

/**
 * A view that shows one or more delivery pipelines: chains of jobs with downstream dependencies, or Pipeline
 * (Jenkinsfile) jobs. The page polls {@code api/json} and renders the {@link Component} model it gets back.
 *
 * <p>Field names are the persisted format of 1.x, which Job DSL's {@code deliveryPipelineView} also writes.
 */
public class DeliveryPipelineView extends View {

    private static final Logger LOG = Logger.getLogger(DeliveryPipelineView.class.getName());

    static final int DEFAULT_INTERVAL = 5;
    static final int DEFAULT_NO_OF_PIPELINES = 3;
    static final int MAX_NO_OF_PIPELINES = 50;
    static final int DEFAULT_CONCURRENT_PIPELINES = 3;
    static final int MAX_CONCURRENT_PIPELINES = 100;
    static final int DEFAULT_SLEEP_SECONDS = 10;
    static final int MAX_SLEEP_SECONDS = 24 * 60 * 60;

    private List<ComponentSpec> componentSpecs;
    private List<RegExpSpec> regexpFirstJobs;

    /** The action the SCM API puts on the primary branch of a multibranch project. */
    private static final String PRIMARY_BRANCH_ACTION = "jenkins.scm.api.metadata.PrimaryInstanceMetadataAction";
    private int noOfPipelines = DEFAULT_NO_OF_PIPELINES;
    private int noOfColumns = 1;
    private String sorting = Sorting.NONE.getId();
    private int updateInterval = DEFAULT_INTERVAL;
    private int maxNumberOfVisiblePipelines = -1;
    private boolean pagingEnabled;
    private boolean showAggregatedPipeline;
    private boolean showSubPipelines;
    private boolean showChanges;
    private boolean showDescription;
    private boolean showTotalBuildTime;
    private boolean showParameters;
    private boolean showTestResults;
    private boolean showStaticAnalysisResults;
    private boolean showPromotions;
    private boolean showAbsoluteDateTime;
    private boolean allowPipelineStart;
    private boolean allowManualTriggers;
    private boolean allowRebuild;
    private boolean allowAbort;

    // The consolidated pipeline. The numbers are objects so that a view saved before they existed, which has neither,
    // gets the defaults: Jenkins reads a view without running its field initializers.
    private boolean showConsolidatedPipeline;
    private Integer noOfConcurrentPipelines = DEFAULT_CONCURRENT_PIPELINES;
    private Integer sleepBetweenConcurrentPipelines = DEFAULT_SLEEP_SECONDS;

    // Options of 1.x that 1117+ does not have. Jenkins reads transient fields from disk, so old configurations still
    // load; they are never written back. The description used to be kept twice and is moved to the view's own.
    private transient String description;
    private transient boolean showAvatars;
    private transient boolean linkRelative;
    private transient boolean linkToConsoleLog;
    private transient boolean showAggregatedChanges;
    private transient String aggregatedChangesGroupingPattern;
    private transient String fullScreenCss;
    private transient String embeddedCss;
    private transient String theme;

    @DataBoundConstructor
    public DeliveryPipelineView(String name) {
        super(name);
    }

    public DeliveryPipelineView(String name, ViewGroup owner) {
        super(name, owner);
    }

    protected Object readResolve() {
        if (super.description == null && description != null) {
            super.description = description;
        }
        description = null;
        sorting = Sorting.fromId(sorting).getId();
        if (componentSpecs != null && componentSpecs.isEmpty()) {
            componentSpecs = null;
        }
        if (regexpFirstJobs != null && regexpFirstJobs.isEmpty()) {
            regexpFirstJobs = null;
        }
        if (updateInterval <= 0) {
            updateInterval = DEFAULT_INTERVAL;
        }
        return this;
    }

    /* ------------------------------------------------------------------ configuration */

    public List<ComponentSpec> getComponentSpecs() {
        return componentSpecs == null ? List.of() : componentSpecs;
    }

    public void setComponentSpecs(List<ComponentSpec> componentSpecs) {
        this.componentSpecs = componentSpecs == null || componentSpecs.isEmpty()
                ? null : new ArrayList<>(componentSpecs);
    }

    public List<RegExpSpec> getRegexpFirstJobs() {
        return regexpFirstJobs == null ? List.of() : regexpFirstJobs;
    }

    public void setRegexpFirstJobs(List<RegExpSpec> regexpFirstJobs) {
        this.regexpFirstJobs = regexpFirstJobs == null || regexpFirstJobs.isEmpty()
                ? null : new ArrayList<>(regexpFirstJobs);
    }

    public int getNoOfPipelines() {
        return noOfPipelines;
    }

    public void setNoOfPipelines(int noOfPipelines) {
        this.noOfPipelines = Math.max(0, Math.min(MAX_NO_OF_PIPELINES, noOfPipelines));
    }

    public int getNoOfColumns() {
        return noOfColumns;
    }

    public void setNoOfColumns(int noOfColumns) {
        this.noOfColumns = Math.max(1, Math.min(3, noOfColumns));
    }

    public String getSorting() {
        return Sorting.fromId(sorting).getId();
    }

    public void setSorting(String sorting) {
        this.sorting = Sorting.fromId(sorting).getId();
    }

    public int getUpdateInterval() {
        return updateInterval <= 0 ? DEFAULT_INTERVAL : updateInterval;
    }

    public void setUpdateInterval(int updateInterval) {
        this.updateInterval = updateInterval <= 0 ? DEFAULT_INTERVAL : updateInterval;
    }

    public int getMaxNumberOfVisiblePipelines() {
        return maxNumberOfVisiblePipelines;
    }

    public void setMaxNumberOfVisiblePipelines(int maxNumberOfVisiblePipelines) {
        this.maxNumberOfVisiblePipelines = maxNumberOfVisiblePipelines;
    }

    public boolean isPagingEnabled() {
        return pagingEnabled;
    }

    /** The 1.x name of {@link #isPagingEnabled()}. */
    public boolean getPagingEnabled() {
        return pagingEnabled;
    }

    public void setPagingEnabled(boolean pagingEnabled) {
        this.pagingEnabled = pagingEnabled;
    }

    public boolean isShowSubPipelines() {
        return showSubPipelines;
    }

    public void setShowSubPipelines(boolean showSubPipelines) {
        this.showSubPipelines = showSubPipelines;
    }

    public boolean isShowAggregatedPipeline() {
        return showAggregatedPipeline;
    }

    public void setShowAggregatedPipeline(boolean showAggregatedPipeline) {
        this.showAggregatedPipeline = showAggregatedPipeline;
    }

    public boolean isShowChanges() {
        return showChanges;
    }

    public void setShowChanges(boolean showChanges) {
        this.showChanges = showChanges;
    }

    public boolean isShowDescription() {
        return showDescription;
    }

    public void setShowDescription(boolean showDescription) {
        this.showDescription = showDescription;
    }

    public boolean isShowTotalBuildTime() {
        return showTotalBuildTime;
    }

    public void setShowTotalBuildTime(boolean showTotalBuildTime) {
        this.showTotalBuildTime = showTotalBuildTime;
    }

    public boolean isShowParameters() {
        return showParameters;
    }

    public void setShowParameters(boolean showParameters) {
        this.showParameters = showParameters;
    }

    public boolean isShowTestResults() {
        return showTestResults;
    }

    public void setShowTestResults(boolean showTestResults) {
        this.showTestResults = showTestResults;
    }

    public boolean isShowStaticAnalysisResults() {
        return showStaticAnalysisResults;
    }

    public void setShowStaticAnalysisResults(boolean showStaticAnalysisResults) {
        this.showStaticAnalysisResults = showStaticAnalysisResults;
    }

    public boolean isShowPromotions() {
        return showPromotions;
    }

    public void setShowPromotions(boolean showPromotions) {
        this.showPromotions = showPromotions;
    }

    public boolean isShowAbsoluteDateTime() {
        return showAbsoluteDateTime;
    }

    public void setShowAbsoluteDateTime(boolean showAbsoluteDateTime) {
        this.showAbsoluteDateTime = showAbsoluteDateTime;
    }

    public boolean isAllowPipelineStart() {
        return allowPipelineStart;
    }

    public void setAllowPipelineStart(boolean allowPipelineStart) {
        this.allowPipelineStart = allowPipelineStart;
    }

    public boolean isAllowManualTriggers() {
        return allowManualTriggers;
    }

    public void setAllowManualTriggers(boolean allowManualTriggers) {
        this.allowManualTriggers = allowManualTriggers;
    }

    public boolean isAllowRebuild() {
        return allowRebuild;
    }

    public void setAllowRebuild(boolean allowRebuild) {
        this.allowRebuild = allowRebuild;
    }

    public boolean isAllowAbort() {
        return allowAbort;
    }

    public void setAllowAbort(boolean allowAbort) {
        this.allowAbort = allowAbort;
    }

    public boolean isShowConsolidatedPipeline() {
        return showConsolidatedPipeline;
    }

    public void setShowConsolidatedPipeline(boolean showConsolidatedPipeline) {
        this.showConsolidatedPipeline = showConsolidatedPipeline;
    }

    /** How many pipelines the consolidated pipeline runs at a time. */
    public int getNoOfConcurrentPipelines() {
        return noOfConcurrentPipelines == null || noOfConcurrentPipelines < 1 ? DEFAULT_CONCURRENT_PIPELINES
                : Math.min(MAX_CONCURRENT_PIPELINES, noOfConcurrentPipelines);
    }

    public void setNoOfConcurrentPipelines(int noOfConcurrentPipelines) {
        this.noOfConcurrentPipelines = noOfConcurrentPipelines < 1 ? DEFAULT_CONCURRENT_PIPELINES
                : Math.min(MAX_CONCURRENT_PIPELINES, noOfConcurrentPipelines);
    }

    /** How many seconds the consolidated pipeline sleeps after a batch has finished, before it starts the next. */
    public int getSleepBetweenConcurrentPipelines() {
        return sleepBetweenConcurrentPipelines == null || sleepBetweenConcurrentPipelines < 0 ? DEFAULT_SLEEP_SECONDS
                : Math.min(MAX_SLEEP_SECONDS, sleepBetweenConcurrentPipelines);
    }

    public void setSleepBetweenConcurrentPipelines(int sleepBetweenConcurrentPipelines) {
        this.sleepBetweenConcurrentPipelines = sleepBetweenConcurrentPipelines < 0 ? DEFAULT_SLEEP_SECONDS
                : Math.min(MAX_SLEEP_SECONDS, sleepBetweenConcurrentPipelines);
    }

    /* ------------------------------------------------------------------ the JSON the page polls */

    @Exported
    public ViewSettings getSettings() {
        return new ViewSettings(noOfPipelines, noOfColumns, getUpdateInterval(), pagingEnabled,
                showAggregatedPipeline, showChanges, showDescription, showTotalBuildTime, showTestResults,
                showStaticAnalysisResults, showPromotions, showAbsoluteDateTime, allowPipelineStart,
                allowManualTriggers, allowRebuild, allowAbort, showSubPipelines, showParameters);
    }

    @Exported
    public long getServerTime() {
        return System.currentTimeMillis();
    }

    /**
     * The components with their pipelines. The request may carry {@code page} and {@code component} to page one
     * component's instances, and {@code fullscreen=true} to switch paging off.
     */
    @Exported
    public List<Component> getComponents() {
        return cached(Stapler.getCurrentRequest2()).components();
    }

    /**
     * The cached model for the request's paging parameters and the current user, with the version that conditional
     * requests compare. The model is built with the permissions of the user it is for, who sees only the jobs they
     * may read, so it is kept per user: a model built for one user is never served to another (JENKINS-34493).
     */
    ModelCache.Cached cached(StaplerRequest2 request) {
        int page = Math.max(1, intParameter(request, "page", 1));
        int pagedComponent = intParameter(request, "component", 1);
        int run = intParameter(request, "run", 0);
        if (run > 0) {
            return ModelCache.get().cached(cacheKey(0, pagedComponent, false) + "|run " + run,
                    () -> resolveRun(pagedComponent, run));
        }
        boolean fullscreen = request != null && Boolean.parseBoolean(request.getParameter("fullscreen"));
        boolean paging = pagingEnabled && !fullscreen;
        return ModelCache.get().cached(cacheKey(page, pagedComponent, paging),
                () -> resolveComponents(page, pagedComponent, paging));
    }

    /**
     * The view opened on one pipeline run, {@code ?component=N&run=B}: only component N, and of it only the pipeline
     * its first job's build B started (for a Pipeline job, run B), however far newer runs have pushed it down. A
     * component or run that does not exist is a component with an error, so the page says so.
     */
    List<Component> resolveRun(int componentIndex, int run) {
        ViewSettings settings = getSettings();
        List<Slot> slots = slots();
        if (componentIndex < 1 || componentIndex > slots.size()) {
            return List.of(Component.failed("Pipeline " + componentIndex, componentIndex,
                    "This view has no pipeline " + componentIndex));
        }
        Slot slot = slots.get(componentIndex - 1);
        if (slot.error() != null) {
            return List.of(Component.failed(slot.name(), componentIndex, slot.error()));
        }
        Job<?, ?> last = slot.lastJobName() == null || slot.lastJobName().isBlank() ? null : findJob(slot.lastJobName());
        try {
            Pipeline pipeline = ComponentSource.forJob(slot.first()).instance(slot.first(), last, run, settings);
            if (pipeline == null) {
                return List.of(Component.failed(slot.name(), componentIndex,
                        "No run #" + run + " of " + slot.first().getFullName()));
            }
            Component component = new Component(slot.name(), componentIndex, JobRef.of(slot.first()), null,
                    List.of(pipeline), null);
            return List.of(settings.showParameters() ? withParameters(component) : component);
        } catch (PipelineException e) {
            return List.of(Component.failed(slot.name(), componentIndex, e.getMessage()));
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Could not resolve run " + run + " of pipeline " + slot.name() + " of view "
                    + getViewName(), e);
            return List.of(Component.failed(slot.name(), componentIndex, "Could not resolve the run: " + e));
        }
    }

    static int intParameter(StaplerRequest2 request, String name, int defaultValue) {
        String value = request == null ? null : request.getParameter(name);
        if (value == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private String cacheKey(int page, int pagedComponent, boolean paging) {
        return getViewUrl() + "|" + getSettings().hashCode() + "|" + getComponentSpecs().hashCode() + "|"
                + getRegexpFirstJobs().hashCode() + "|" + sorting + "|" + maxNumberOfVisiblePipelines + "|"
                + (showConsolidatedPipeline ? getNoOfConcurrentPipelines() + "x" + getSleepBetweenConcurrentPipelines()
                        : "-") + "|"
                + (paging ? pagedComponent + "/" + page : "-") + "|" + Jenkins.getAuthentication2().getName();
    }

    /**
     * A pipeline the view is configured to show, before its builds are looked at: what it is called and where it
     * starts and ends, or why it cannot be shown.
     */
    private record Slot(String name, Job<?, ?> first, String lastJobName, boolean showUpstream, String error,
                        boolean runAlone) {

        Slot(String name, Job<?, ?> first, String lastJobName, boolean showUpstream, String error) {
            this(name, first, lastJobName, showUpstream, error, false);
        }
    }

    /** The pipelines in the order of the configuration: the components, then what the regular expressions find. */
    private List<Slot> slots() {
        List<Slot> slots = new ArrayList<>();
        for (ComponentSpec spec : getComponentSpecs()) {
            Job<?, ?> first = findJob(spec.getFirstJob());
            ItemGroup<?> group = first == null ? findGroup(spec.getFirstJob()) : null;
            if (group != null) {
                List<Job<?, ?>> jobs = jobsOf(group);
                if (jobs.isEmpty()) {
                    slots.add(new Slot(spec.getName(), null, null, false, "No jobs in " + spec.getFirstJob() + " yet"));
                }
                for (Job<?, ?> job : jobs) {
                    // every pipeline of a folder marked to run alone runs alone
                    slots.add(new Slot(spec.getName() + " / " + Functions.getRelativeDisplayNameFrom(job, group), job,
                            null, spec.isShowUpstream(), null, spec.isRunAlone()));
                }
                continue;
            }
            slots.add(new Slot(spec.getName(), first, spec.getLastJob(), spec.isShowUpstream(),
                    first == null ? "Could not find job " + spec.getFirstJob() : null, spec.isRunAlone()));
        }
        for (RegExpSpec spec : getRegexpFirstJobs()) {
            for (Map.Entry<String, Job<?, ?>> match : matches(spec.getRegexp()).entrySet()) {
                // every pipeline a regular expression marked to run alone matches runs alone
                slots.add(new Slot(match.getKey(), match.getValue(), null, spec.isShowUpstream(), null,
                        spec.isRunAlone()));
            }
        }
        return slots;
    }

    List<Component> resolveComponents(int page, int pagedComponent, boolean paging) {
        List<Component> components = new ArrayList<>();
        ViewSettings settings = getSettings();
        List<Slot> slots = slots();
        int index = 1;
        for (Slot slot : slots) {
            components.add(slot.error() != null ? Component.failed(slot.name(), index, slot.error())
                    : resolve(slot.name(), slot.first(), slot.lastJobName(), slot.showUpstream(), index,
                            index == pagedComponent ? page : 1, paging, settings));
            index++;
        }
        components.sort(Sorting.fromId(sorting).comparator());
        if (maxNumberOfVisiblePipelines > 0 && components.size() > maxNumberOfVisiblePipelines) {
            components = new ArrayList<>(components.subList(0, maxNumberOfVisiblePipelines));
        }
        if (showConsolidatedPipeline) {
            components.add(0, ConsolidatedComponent.of(ConsolidatedRuns.get().of(getViewUrl()),
                    targets(slots, durationsOf(components)), getNoOfConcurrentPipelines(),
                    getSleepBetweenConcurrentPipelines(), columnsOf(components)));
        }
        return components;
    }

    /* ------------------------------------------------------------------ the consolidated pipeline */

    /**
     * The pipelines the consolidated pipeline runs: every pipeline of the view whose jobs are found, in the order of
     * the configuration, whatever the sorting and however many the view shows.
     */
    private List<ConsolidatedRuns.Target> targets(List<Slot> slots, Map<String, Long> durations) {
        List<ConsolidatedRuns.Target> targets = new ArrayList<>();
        for (Slot slot : slots) {
            if (slot.error() != null) {
                continue;
            }
            Job<?, ?> last = slot.lastJobName() == null || slot.lastJobName().isBlank() ? null
                    : findJob(slot.lastJobName());
            if (last != null || slot.lastJobName() == null || slot.lastJobName().isBlank()) {
                String first = slot.first().getFullName();
                targets.add(new ConsolidatedRuns.Target(slot.name(), first, last == null ? null : last.getFullName(),
                        durations.getOrDefault(first, -1L), slot.runAlone()));
            }
        }
        return targets;
    }

    /**
     * How long the newest pipeline instance of each component took that ran to a good end, by the job the component
     * starts with: what the expected end of a run goes by for a pipeline that was never part of one.
     */
    private static Map<String, Long> durationsOf(List<Component> components) {
        Map<String, Long> durations = new LinkedHashMap<>();
        for (Component component : components) {
            if (component.firstJob() == null || component.consolidated() != null) {
                continue;
            }
            for (Pipeline pipeline : component.pipelines()) {
                long took = ConsolidatedComponent.wallDuration(pipeline);
                if (took > 0) {
                    durations.putIfAbsent(component.firstJob().fullName(), took);
                    break;
                }
            }
        }
        return durations;
    }

    /** How many columns the widest pipeline among the components takes. */
    private static int columnsOf(List<Component> components) {
        int columns = 0;
        for (Component component : components) {
            for (Pipeline pipeline : component.pipelines()) {
                for (Stage stage : pipeline.stages()) {
                    columns = Math.max(columns, stage.column() + 1);
                }
            }
        }
        return columns;
    }

    /**
     * Starts a run of the consolidated pipeline: the pipelines of the view, a few at a time. The user must be
     * allowed to build the first job of every one, because the batches after the first start without the user.
     */
    @RequirePOST
    public HttpResponse doStartConsolidated() {
        if (!showConsolidatedPipeline) {
            return HttpResponses.errorWithoutStack(403, "The consolidated pipeline is not enabled for this view");
        }
        if (!allowPipelineStart) {
            return HttpResponses.errorWithoutStack(403, "Starting pipelines is not enabled for this view");
        }
        // the model the page shows, mostly from the cache, tells how long each pipeline took the last time
        List<ConsolidatedRuns.Target> targets = targets(slots(),
                durationsOf(cached(Stapler.getCurrentRequest2()).components()));
        if (targets.isEmpty()) {
            return HttpResponses.errorWithoutStack(400, "The view has no pipelines to run");
        }
        List<String> jobs = new ArrayList<>();
        for (ConsolidatedRuns.Target target : targets) {
            jobs.add(target.jobFullName());
        }
        if (!Consolidated.mayBuildAll(jobs)) {
            return HttpResponses.errorWithoutStack(403, "Running every pipeline of the view needs the permission to"
                    + " build the first job of each");
        }
        try {
            User user = User.current();
            ConsolidatedRuns.get().start(getViewUrl(), getViewName(), targets, getNoOfConcurrentPipelines(),
                    getSleepBetweenConcurrentPipelines(), user == null ? null : user.getId(), currentUserName());
            return HttpResponses.ok();
        } catch (PipelineException e) {
            return HttpResponses.errorWithoutStack(409, e.getMessage());
        }
    }

    /**
     * Stops the run of the consolidated pipeline: no further batch starts, the pipelines that are running go on.
     * Whoever may build the first job of every pipeline of the run may stop it.
     */
    @RequirePOST
    public HttpResponse doStopConsolidated() {
        if (!showConsolidatedPipeline || !allowPipelineStart) {
            return HttpResponses.errorWithoutStack(403, "The consolidated pipeline cannot be started or stopped from"
                    + " this view");
        }
        ConsolidatedRun run = ConsolidatedRuns.get().of(getViewUrl());
        if (run != null && !Consolidated.mayBuildAll(run.jobs())) {
            return HttpResponses.errorWithoutStack(403, "Stopping the run needs the permission to build the first job"
                    + " of each of its pipelines");
        }
        try {
            ConsolidatedRuns.get().stop(getViewUrl(), currentUserName());
            return HttpResponses.ok();
        } catch (PipelineException e) {
            return HttpResponses.errorWithoutStack(409, e.getMessage());
        }
    }

    private static String currentUserName() {
        User user = User.current();
        return user == null ? "anonymous" : user.getDisplayName();
    }

    private Component resolve(String name, Job<?, ?> first, String lastJobName, boolean showUpstream, int index,
                              int page, boolean paging, ViewSettings settings) {
        Job<?, ?> last = null;
        if (lastJobName != null && !lastJobName.isBlank()) {
            last = findJob(lastJobName);
            if (last == null) {
                return Component.failed(name, index, "Could not find job " + lastJobName);
            }
        }
        try {
            ComponentSource source = ComponentSource.forJob(first);
            Component component = source.resolve(new ComponentRequest(name, index, first, last, showUpstream,
                    getOwnerItemGroup(), settings, page, paging));
            return settings.showParameters() ? withParameters(component) : component;
        } catch (PipelineException e) {
            return Component.failed(name, index, e.getMessage());
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Could not resolve pipeline " + name + " of view " + getViewName(), e);
            return Component.failed(name, index, "Could not resolve the pipeline: " + e);
        }
    }

    /** The component with the parameters each of its pipelines' first build ran with, sensitive values masked. */
    static Component withParameters(Component component) {
        if (component.pipelines().isEmpty()) {
            return component;
        }
        List<Pipeline> pipelines = new ArrayList<>(component.pipelines().size());
        for (Pipeline pipeline : component.pipelines()) {
            Run<?, ?> run = pipeline.aggregated() || pipeline.buildNumber() == null || pipeline.jobFullName() == null
                    ? null : runOf(pipeline.jobFullName(), pipeline.buildNumber());
            pipelines.add(run == null ? pipeline : pipeline.withParameters(Parameter.of(run)));
        }
        return component.withPipelines(pipelines);
    }

    private static Run<?, ?> runOf(String jobFullName, int number) {
        Job<?, ?> job = Jenkins.get().getItemByFullName(jobFullName, Job.class);
        return job == null ? null : job.getBuildByNumber(number);
    }

    /** The job with the given name relative to the view's item group, or null. */
    Job<?, ?> findJob(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        ItemGroup<?> context = getOwnerItemGroup();
        return Jenkins.get().getItem(name.trim(), context == null ? Jenkins.get() : context, Job.class);
    }

    /**
     * The multibranch project or folder with the given name relative to the view's item group, or null. Such a
     * component becomes one pipeline per job inside the group.
     */
    ItemGroup<?> findGroup(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        ItemGroup<?> context = getOwnerItemGroup();
        Item item = Jenkins.get().getItem(name.trim(), context == null ? Jenkins.get() : context, Item.class);
        return item instanceof ItemGroup<?> group ? group : null;
    }

    /** The jobs a pipeline can start at inside the group: the primary branch of a multibranch project first, then by name. */
    static List<Job<?, ?>> jobsOf(ItemGroup<?> group) {
        List<Job<?, ?>> result = new ArrayList<>();
        for (Job<?, ?> job : Items.getAllItems(group, Job.class)) {
            if (isPipelineStart(job)) {
                result.add(job);
            }
        }
        result.sort(Comparator.comparing((Job<?, ?> job) -> !isPrimaryBranch(job))
                .thenComparing(job -> Functions.getRelativeDisplayNameFrom(job, group), String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    /** Whether the job is the primary branch of its multibranch project, as the SCM API marks it. */
    private static boolean isPrimaryBranch(Job<?, ?> job) {
        for (hudson.model.Action action : job.getAllActions()) {
            if (PRIMARY_BRANCH_ACTION.equals(action.getClass().getName())) {
                return true;
            }
        }
        return false;
    }

    /** Jobs whose full name matches the expression, keyed by its first capture group, in item order. */
    static Map<String, Job<?, ?>> matches(String regexp) {
        Map<String, Job<?, ?>> result = new LinkedHashMap<>();
        if (regexp == null || regexp.isBlank()) {
            return result;
        }
        Pattern pattern;
        try {
            pattern = Pattern.compile(regexp);
        } catch (PatternSyntaxException e) {
            LOG.log(Level.WARNING, "Ignoring invalid pipeline expression " + regexp, e);
            return result;
        }
        for (Job<?, ?> job : Jenkins.get().getAllItems(Job.class)) {
            Matcher matcher = pattern.matcher(job.getFullName());
            if (matcher.find() && matcher.groupCount() >= 1 && isPipelineStart(job)) {
                result.putIfAbsent(matcher.group(1), job);
            }
        }
        return result;
    }

    static boolean isPipelineStart(Job<?, ?> job) {
        for (ComponentSource source : ComponentSource.all()) {
            if (source.supports(job)) {
                return true;
            }
        }
        return false;
    }

    /* ------------------------------------------------------------------ actions the page posts */

    /** The prefix of the request parameters that carry the values typed into a manual step's form. */
    static final String VALUE_PREFIX = "value.";

    /**
     * Triggers a manually triggered task, continuing from a build of its upstream job. Parameters named
     * {@code value.<name>}, from the form {@link #doManualStepParameters} describes, take the place of the upstream
     * build's values and the defaults.
     */
    @RequirePOST
    public HttpResponse doManualStep(@QueryParameter String project, @QueryParameter String upstream,
                                     @QueryParameter String buildId) {
        if (!allowManualTriggers) {
            return HttpResponses.errorWithoutStack(403, "Manual triggers are not enabled for this view");
        }
        Map<String, String> typed = typedValues(Stapler.getCurrentRequest2());
        if (!typed.isEmpty()) {
            return action(project, buildId, (source, job, number) -> {
                if (!(job instanceof AbstractProject<?, ?> target)
                        || !(findJobByFullName(upstream) instanceof AbstractProject<?, ?> from)) {
                    throw new PipelineException("Only a manual step between chained jobs takes parameters");
                }
                ManualStepTrigger.startWithValues(target, from, number, typed);
            });
        }
        return action(project, buildId, (source, job, number) ->
                source.triggerManual(job, findJobByFullName(upstream), number, getOwnerItemGroup()));
    }

    private static Map<String, String> typedValues(StaplerRequest2 request) {
        Map<String, String> typed = new LinkedHashMap<>();
        if (request != null) {
            for (Map.Entry<String, String[]> entry : request.getParameterMap().entrySet()) {
                if (entry.getKey().startsWith(VALUE_PREFIX) && entry.getValue().length > 0) {
                    typed.put(entry.getKey().substring(VALUE_PREFIX.length()), entry.getValue()[0]);
                }
            }
        }
        return typed;
    }

    /**
     * The form a manual step opens before it starts a parameterized job: {@code editable} is true when the step takes
     * typed values (the plugin's own manual step does; the Build Pipeline plugin's starts with the upstream values),
     * and {@code parameters} lists the fields, prefilled from the upstream build and the defaults, passwords empty.
     * Answers to users who may build the job, as the trigger itself does.
     */
    @SuppressWarnings("lgtm[jenkins/csrf]")
    public HttpResponse doManualStepParameters(@QueryParameter String project, @QueryParameter String upstream,
                                               @QueryParameter String buildId) {
        if (!allowManualTriggers) {
            return HttpResponses.errorWithoutStack(403, "Manual triggers are not enabled for this view");
        }
        if (!(findJobByFullName(project) instanceof AbstractProject<?, ?> target)
                || !(findJobByFullName(upstream) instanceof AbstractProject<?, ?> from)) {
            return HttpResponses.errorWithoutStack(404, "No such chained jobs: " + project + ", " + upstream);
        }
        target.checkPermission(Item.BUILD);
        int number = intParameter(Stapler.getCurrentRequest2(), "buildId", -1);
        AbstractBuild<?, ?> build = from.getBuildByNumber(number);
        if (build == null) {
            return HttpResponses.errorWithoutStack(404, "Build " + buildId + " of " + from.getFullName() + " does not exist");
        }
        JSONArray fields = new JSONArray();
        boolean editable = ManualStepTrigger.ownStep(target, from);
        if (editable) {
            for (ParameterField field : ManualStepTrigger.formOf(target, build)) {
                JSONObject json = new JSONObject();
                json.put("name", field.name());
                json.put("type", field.type());
                json.put("value", field.value());
                json.put("choices", JSONArray.fromObject(field.choices()));
                json.put("description", field.description());
                fields.add(json);
            }
        }
        JSONObject result = new JSONObject();
        result.put("editable", editable);
        result.put("parameters", fields);
        return new HttpResponse() {
            @Override
            public void generateResponse(StaplerRequest2 req, StaplerResponse2 rsp, Object node) throws IOException {
                rsp.setContentType("application/json;charset=UTF-8");
                rsp.setHeader("Cache-Control", "no-store");
                rsp.getWriter().write(result.toString());
            }
        };
    }

    /**
     * Schedules a build of the job like the one with the given number, or when a stage is named, restarts that
     * build from the stage.
     */
    @RequirePOST
    public HttpResponse doRebuild(@QueryParameter String project, @QueryParameter String buildId,
                                  @QueryParameter String stage) {
        if (!allowRebuild) {
            return HttpResponses.errorWithoutStack(403, "Rebuilding is not enabled for this view");
        }
        return action(project, buildId, (source, job, number) -> source.rebuild(job, number, stage));
    }

    /** Stops the build with the given number. */
    @RequirePOST
    public HttpResponse doAbort(@QueryParameter String project, @QueryParameter String buildId) {
        if (!allowAbort) {
            return HttpResponses.errorWithoutStack(403, "Aborting builds is not enabled for this view");
        }
        return action(project, buildId, ComponentSource::abort);
    }

    /** Lets a Pipeline run continue past the input step the given task, or else the run, is waiting at. */
    @RequirePOST
    public HttpResponse doProceedInput(@QueryParameter String project, @QueryParameter String buildId,
                                       @QueryParameter String task) {
        return action(project, buildId, (source, job, number) -> source.proceedInput(job, number, task));
    }

    private interface Action {
        void perform(ComponentSource source, Job<?, ?> job, int buildNumber) throws PipelineException;
    }

    private HttpResponse action(String project, String buildId, Action action) {
        Job<?, ?> job = findJobByFullName(project);
        if (job == null) {
            return HttpResponses.errorWithoutStack(404, "No such job: " + project);
        }
        int number;
        try {
            number = Integer.parseInt(buildId == null ? "" : buildId.trim());
        } catch (NumberFormatException e) {
            return HttpResponses.errorWithoutStack(400, "Not a build number: " + buildId);
        }
        try {
            action.perform(ComponentSource.forJob(job), job, number);
            return HttpResponses.ok();
        } catch (PipelineException e) {
            LOG.log(Level.FINE, "Action on " + project + " #" + buildId + " failed", e);
            return HttpResponses.errorWithoutStack(400, e.getMessage());
        }
    }

    private static Job<?, ?> findJobByFullName(String fullName) {
        return fullName == null ? null : Jenkins.get().getItemByFullName(fullName, Job.class);
    }

    /* ------------------------------------------------------------------ View */

    @Override
    public Api getApi() {
        return new PipelineApi(this);
    }

    @Override
    public Collection<TopLevelItem> getItems() {
        Set<TopLevelItem> items = new LinkedHashSet<>();
        for (ComponentSpec spec : getComponentSpecs()) {
            Job<?, ?> first = findJob(spec.getFirstJob());
            if (first != null) {
                addJobs(items, first, findJob(spec.getLastJob()));
                continue;
            }
            ItemGroup<?> group = findGroup(spec.getFirstJob());
            if (group instanceof TopLevelItem groupItem) {
                items.add(groupItem);
            }
            if (group != null) {
                for (Job<?, ?> job : jobsOf(group)) {
                    if (job instanceof TopLevelItem jobItem) {
                        items.add(jobItem);
                    }
                }
            }
        }
        for (RegExpSpec spec : getRegexpFirstJobs()) {
            for (Job<?, ?> job : matches(spec.getRegexp()).values()) {
                addJobs(items, job, null);
            }
        }
        return items;
    }

    private static void addJobs(Set<TopLevelItem> into, Job<?, ?> first, Job<?, ?> last) {
        if (first == null) {
            return;
        }
        try {
            for (Job<?, ?> job : ComponentSource.forJob(first).jobsOf(first, last)) {
                if (job instanceof TopLevelItem item) {
                    into.add(item);
                }
            }
        } catch (PipelineException e) {
            LOG.log(Level.FINE, "Cannot list the jobs of " + first.getFullName(), e);
        }
    }

    @Override
    public boolean contains(TopLevelItem item) {
        return getItems().contains(item);
    }

    @Override
    public void onJobRenamed(Item item, String oldName, String newName) {
        if (componentSpecs == null || oldName == null) {
            return;
        }
        Iterator<ComponentSpec> it = componentSpecs.iterator();
        while (it.hasNext()) {
            ComponentSpec spec = it.next();
            if (oldName.equals(spec.getFirstJob())) {
                if (newName == null) {
                    it.remove();
                    continue;
                }
                spec.setFirstJob(newName);
            }
            if (oldName.equals(spec.getLastJob())) {
                if (newName == null) {
                    it.remove();
                    continue;
                }
                spec.setLastJob(newName);
            }
        }
    }

    @Override
    protected void submit(StaplerRequest2 req) throws IOException, ServletException, Descriptor.FormException {
        req.bindJSON(this, req.getSubmittedForm());
        setComponentSpecs(req.bindJSONToList(ComponentSpec.class, req.getSubmittedForm().get("componentSpecs")));
        setRegexpFirstJobs(req.bindJSONToList(RegExpSpec.class, req.getSubmittedForm().get("regexpFirstJobs")));
    }

    @Override
    @RequirePOST
    public Item doCreateItem(StaplerRequest2 req, StaplerResponse2 rsp) throws IOException, ServletException {
        ItemGroup<? extends TopLevelItem> owner = getOwnerItemGroup();
        (owner instanceof AccessControlled controlled ? controlled : Jenkins.get()).checkPermission(Item.CREATE);
        if (owner instanceof jenkins.model.ModifiableTopLevelItemGroup group) {
            return group.doCreateItem(req, rsp);
        }
        return Jenkins.get().doCreateItem(req, rsp);
    }

    /* ------------------------------------------------------------------ descriptors and specs */

    /**
     * Form validation and list filling happen on the view's configuration page: the caller must be allowed to
     * configure the view, or to create one where there is none yet.
     */
    static void checkConfigure(View view, ViewGroup owner) {
        if (view != null) {
            view.checkPermission(View.CONFIGURE);
        } else if (owner != null) {
            owner.checkPermission(View.CREATE);
        } else {
            Jenkins.get().checkPermission(View.CREATE);
        }
    }

    /**
     * The options {@code from} to {@code to} of a number picker, the stored value selected. A stored value outside
     * that range is kept as an extra option, so that saving the form unchanged keeps it too.
     */
    static ListBoxModel numberOptions(int from, int to, String current) {
        String stored = current == null ? "" : current.trim();
        ListBoxModel options = new ListBoxModel();
        boolean found = false;
        for (int i = from; i <= to; i++) {
            String value = String.valueOf(i);
            boolean selected = value.equals(stored);
            found |= selected;
            options.add(new ListBoxModel.Option(value, value, selected));
        }
        if (!found && !stored.isEmpty()) {
            options.add(0, new ListBoxModel.Option(stored, stored, true));
        }
        return options;
    }

    @Extension
    @Symbol("deliveryPipelineView")
    public static class DescriptorImpl extends ViewDescriptor {

        @NonNull
        @Override
        public String getDisplayName() {
            return "Delivery Pipeline View";
        }

        // The validators below are cheap, change nothing and reveal nothing, so they need no POST protection.

        @SuppressWarnings("lgtm[jenkins/csrf]")
        public ListBoxModel doFillNoOfColumnsItems(@AncestorInPath View view, @AncestorInPath ViewGroup owner,
                                                   @QueryParameter String noOfColumns) {
            checkConfigure(view, owner);
            return numberOptions(1, 3, noOfColumns);
        }

        @SuppressWarnings("lgtm[jenkins/csrf]")
        public ListBoxModel doFillNoOfPipelinesItems(@AncestorInPath View view, @AncestorInPath ViewGroup owner,
                                                     @QueryParameter String noOfPipelines) {
            checkConfigure(view, owner);
            return numberOptions(0, MAX_NO_OF_PIPELINES, noOfPipelines);
        }

        @SuppressWarnings("lgtm[jenkins/csrf]")
        public ListBoxModel doFillSortingItems(@AncestorInPath View view, @AncestorInPath ViewGroup owner,
                                               @QueryParameter String sorting) {
            checkConfigure(view, owner);
            Sorting current = Sorting.fromId(sorting);
            ListBoxModel options = new ListBoxModel();
            for (Sorting option : Sorting.values()) {
                options.add(new ListBoxModel.Option(option.getDisplayName(), option.getId(), option == current));
            }
            return options;
        }

        @SuppressWarnings("lgtm[jenkins/csrf]")
        public FormValidation doCheckUpdateInterval(@AncestorInPath View view, @AncestorInPath ViewGroup owner,
                                                    @QueryParameter String value) {
            checkConfigure(view, owner);
            try {
                return Integer.parseInt(value) > 0 ? FormValidation.ok()
                        : FormValidation.error("The update interval must be at least one second");
            } catch (NumberFormatException e) {
                return FormValidation.error("The update interval must be a whole number of seconds");
            }
        }

        @SuppressWarnings("lgtm[jenkins/csrf]")
        public FormValidation doCheckNoOfConcurrentPipelines(@AncestorInPath View view,
                                                             @AncestorInPath ViewGroup owner,
                                                             @QueryParameter String value) {
            checkConfigure(view, owner);
            try {
                int number = Integer.parseInt(value == null ? "" : value.trim());
                return number >= 1 && number <= MAX_CONCURRENT_PIPELINES ? FormValidation.ok()
                        : FormValidation.error("Between 1 and " + MAX_CONCURRENT_PIPELINES + " pipelines can run at a time");
            } catch (NumberFormatException e) {
                return FormValidation.error("The number of concurrent pipelines must be a whole number");
            }
        }

        @SuppressWarnings("lgtm[jenkins/csrf]")
        public FormValidation doCheckSleepBetweenConcurrentPipelines(@AncestorInPath View view,
                                                                     @AncestorInPath ViewGroup owner,
                                                                     @QueryParameter String value) {
            checkConfigure(view, owner);
            try {
                int seconds = Integer.parseInt(value == null ? "" : value.trim());
                return seconds >= 0 && seconds <= MAX_SLEEP_SECONDS ? FormValidation.ok()
                        : FormValidation.error("The sleep time must be between 0 and " + MAX_SLEEP_SECONDS + " seconds");
            } catch (NumberFormatException e) {
                return FormValidation.error("The sleep time must be a whole number of seconds");
            }
        }
    }

    /** One pipeline of the view: the job it starts with and, optionally, the one it ends with. */
    public static class ComponentSpec implements Describable<ComponentSpec> {
        private String name;
        private String firstJob;
        private String lastJob;
        private boolean showUpstream;
        /** Whether a run of the consolidated pipeline gives this pipeline a batch of its own; false when not saved. */
        private boolean runAlone;

        @DataBoundConstructor
        public ComponentSpec(String name, String firstJob, String lastJob, boolean showUpstream) {
            this.name = name;
            this.firstJob = firstJob;
            this.lastJob = lastJob == null || lastJob.isBlank() ? null : lastJob;
            this.showUpstream = showUpstream;
        }

        public String getName() {
            return name;
        }

        public String getFirstJob() {
            return firstJob;
        }

        public void setFirstJob(String firstJob) {
            this.firstJob = firstJob;
        }

        public String getLastJob() {
            return lastJob;
        }

        public void setLastJob(String lastJob) {
            this.lastJob = lastJob;
        }

        public boolean isShowUpstream() {
            return showUpstream;
        }

        /**
         * Whether a run of the consolidated pipeline builds this pipeline in a batch of its own, with nothing else
         * beside it, whatever the number of concurrent pipelines: such as a deploy of the controller itself.
         */
        public boolean isRunAlone() {
            return runAlone;
        }

        @DataBoundSetter
        public void setRunAlone(boolean runAlone) {
            this.runAlone = runAlone;
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(name, firstJob, lastJob, showUpstream, runAlone);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ComponentSpec spec && java.util.Objects.equals(name, spec.name)
                    && java.util.Objects.equals(firstJob, spec.firstJob) && java.util.Objects.equals(lastJob, spec.lastJob)
                    && showUpstream == spec.showUpstream && runAlone == spec.runAlone;
        }

        @Extension
        public static class DescriptorImpl extends Descriptor<ComponentSpec> {
            @NonNull
            @Override
            public String getDisplayName() {
                return "";
            }

            // The initial and the final job are text boxes that complete and check what is typed, as the job fields
            // of Jenkins itself are. They used to be lists of every job of the controller, one list per field:
            // with thousands of jobs that is more than a megabyte and thousands of options for each field of each
            // component, and a view of twenty components took minutes to open its form. A text box also writes back
            // exactly what is stored, whether a full name, as Job DSL writes it, or one relative to the view's folder.

            /**
             * Completes what is typed to the names of the jobs, and of the folders and multibranch projects around
             * them: relative to the view's folder, from the top with a leading slash, from the folders above with
             * "../", and as full names, which is how seed jobs spell them.
             */
            @SuppressWarnings("lgtm[jenkins/csrf]")
            public AutoCompletionCandidates doAutoCompleteFirstJob(@AncestorInPath View view,
                                                                   @AncestorInPath ViewGroup owner,
                                                                   @AncestorInPath ItemGroup<?> context,
                                                                   @QueryParameter String value) {
                checkConfigure(view, owner);
                return candidates(TopLevelItem.class, value, context);
            }

            /** Completes what is typed to the names of chained jobs, spelled as for the initial job. */
            @SuppressWarnings("lgtm[jenkins/csrf]")
            public AutoCompletionCandidates doAutoCompleteLastJob(@AncestorInPath View view,
                                                                  @AncestorInPath ViewGroup owner,
                                                                  @AncestorInPath ItemGroup<?> context,
                                                                  @QueryParameter String value) {
                checkConfigure(view, owner);
                return candidates(AbstractProject.class, value, context);
            }

            private static <T extends Item> AutoCompletionCandidates candidates(Class<T> type, String value,
                                                                                ItemGroup<?> context) {
                String typed = value == null ? "" : value;
                ItemGroup<?> base = context == null ? Jenkins.get() : context;
                AutoCompletionCandidates candidates = AutoCompletionCandidates.ofJobNames(type, typed, base);
                if (base != Jenkins.get() && !typed.startsWith("/") && !typed.startsWith(".")) {
                    // a full name without a leading slash, which the view resolves when nothing in its folder matches
                    for (String fullName : AutoCompletionCandidates.ofJobNames(type, typed, Jenkins.get()).getValues()) {
                        if (!candidates.getValues().contains(fullName)) {
                            candidates.add(fullName);
                        }
                    }
                }
                return candidates;
            }

            /** The item the view would find under the name, or null; one the caller may not read counts as missing. */
            private static Item find(String name, ItemGroup<?> context) {
                try {
                    return Jenkins.get().getItem(name, context == null ? Jenkins.get() : context, Item.class);
                } catch (AccessDeniedException e) {
                    return null;
                }
            }

            private static FormValidation missing(String name, Class<? extends Item> type, ItemGroup<?> context) {
                Item nearest = Items.findNearest(type, name, context == null ? Jenkins.get() : context);
                return FormValidation.error("No such job: " + name + (nearest == null ? ""
                        : ". Did you mean " + nearest.getRelativeNameFrom(context == null ? Jenkins.get() : context) + "?"));
            }

            @SuppressWarnings("lgtm[jenkins/csrf]")
            public FormValidation doCheckFirstJob(@AncestorInPath View view, @AncestorInPath ViewGroup owner,
                                                  @AncestorInPath ItemGroup<?> context,
                                                  @QueryParameter String value) {
                checkConfigure(view, owner);
                String name = value == null ? "" : value.trim();
                if (name.isEmpty()) {
                    return FormValidation.error("Please name the job the pipeline starts with");
                }
                Item item = find(name, context);
                if (item instanceof Job<?, ?> job) {
                    return isPipelineStart(job) ? FormValidation.ok()
                            : FormValidation.error("No pipeline can start at " + job.getFullDisplayName() + " ("
                                    + job.getClass().getSimpleName() + ")");
                }
                if (item instanceof ItemGroup<?> group) {
                    int jobs = jobsOf(group).size();
                    return jobs == 0 ? FormValidation.warning("No jobs in " + name + " yet")
                            : FormValidation.ok("One pipeline for each of the " + jobs + " jobs in it");
                }
                return missing(name, Job.class, context);
            }

            @SuppressWarnings("lgtm[jenkins/csrf]")
            public FormValidation doCheckLastJob(@AncestorInPath View view, @AncestorInPath ViewGroup owner,
                                                 @AncestorInPath ItemGroup<?> context,
                                                 @QueryParameter String value) {
                checkConfigure(view, owner);
                String name = value == null ? "" : value.trim();
                if (name.isEmpty()) {
                    return FormValidation.ok();
                }
                Item item = find(name, context);
                if (item instanceof AbstractProject) {
                    return FormValidation.ok();
                }
                return item == null ? missing(name, AbstractProject.class, context)
                        : FormValidation.error("Only a chained job can end a pipeline, and " + item.getFullDisplayName()
                                + " is not one");
            }

            @SuppressWarnings("lgtm[jenkins/csrf]")
            public FormValidation doCheckName(@AncestorInPath View view, @AncestorInPath ViewGroup owner,
                                              @QueryParameter String value) {
                checkConfigure(view, owner);
                return value == null || value.isBlank() ? FormValidation.error("Please supply a title")
                        : FormValidation.ok();
            }
        }
    }

    /** Pipelines found by a regular expression over job names; the capture group names the pipeline. */
    public static class RegExpSpec implements Describable<RegExpSpec> {
        private String regexp;
        private boolean showUpstream;
        /** Whether a run of the consolidated pipeline gives this pipeline a batch of its own; false when not saved. */
        private boolean runAlone;

        @DataBoundConstructor
        public RegExpSpec(String regexp, boolean showUpstream) {
            this.regexp = regexp == null ? null : regexp.trim();
            this.showUpstream = showUpstream;
        }

        public String getRegexp() {
            return regexp;
        }

        public boolean isShowUpstream() {
            return showUpstream;
        }

        /**
         * Whether a run of the consolidated pipeline builds each pipeline this expression matches in a batch of its
         * own, with nothing else beside it, whatever the number of concurrent pipelines.
         */
        public boolean isRunAlone() {
            return runAlone;
        }

        @DataBoundSetter
        public void setRunAlone(boolean runAlone) {
            this.runAlone = runAlone;
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(regexp, showUpstream, runAlone);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof RegExpSpec spec && java.util.Objects.equals(regexp, spec.regexp)
                    && showUpstream == spec.showUpstream && runAlone == spec.runAlone;
        }

        @Extension
        public static class DescriptorImpl extends Descriptor<RegExpSpec> {
            @NonNull
            @Override
            public String getDisplayName() {
                return "RegExp";
            }

            @SuppressWarnings("lgtm[jenkins/csrf]")
            public FormValidation doCheckRegexp(@AncestorInPath View view, @AncestorInPath ViewGroup owner,
                                                @QueryParameter String value) {
                checkConfigure(view, owner);
                if (value == null || value.isBlank()) {
                    return FormValidation.error("The regular expression cannot be blank");
                }
                try {
                    int groups = Pattern.compile(value).matcher("").groupCount();
                    if (groups == 0) {
                        return FormValidation.error("No capture group defined");
                    }
                    if (groups > 1) {
                        return FormValidation.error("Too many capture groups defined");
                    }
                    return FormValidation.ok();
                } catch (PatternSyntaxException e) {
                    return FormValidation.error(e, "Syntax error in the regular expression");
                }
            }
        }
    }
}
