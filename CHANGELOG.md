# Changelog

Release notes are generated on GitHub for every release:

<https://github.com/jenkinsci/delivery-pipeline-plugin/releases/>

### Unreleased

- **A pipeline can run alone in the consolidated pipeline.** *Run alone in the consolidated pipeline* (`runAlone`)
  on a component, or on a regular expression for every pipeline it matches, gives the pipeline a batch of its own in
  its place in the order, whatever the number of concurrent pipelines; the drawing between runs shows the same
  batches a run builds.
- A consolidated pipeline no longer ends a batch early when a downstream job is between the queue and its first
  build: a pipeline's end is confirmed under the queue's lock.
- **The view's error banner says what went wrong and what to do** instead of "Error communicating to server!": an
  ended session (after a controller restart) offers to sign in again, a restart or an unreachable server shows amber
  and clears by itself, and each says how old the board is. The stage arrows are redrawn when the banner shows or
  goes, instead of staying where the stages were before it pushed them down.
- **A board Jenkins refuses polls less and less often.** After a 401 or 403 (the session ended, or Read was
  taken away) the wait before the next poll doubles with each refusal, from the update interval up to five minutes,
  and the banner says when it checks again; coming back to the tab checks at once, and the first answer returns the
  board to its interval. A restart's 502/503/504 or no answer still retries at the interval.
- **A stage opens into its sub-pipeline.** With the view's new *Open stages into their sub-pipelines* option, a
  Pipeline run's stages stay its own and the runs each stage started open under the stage graph on a click: the
  pipeline a `SubPipelineAction` (public API, and the `subPipeline` step) on the stage's run names, or else the builds
  that run started, one row each. The stage's box shows one dot per lane. `api/json` gains `subPipeline` on stages
  and `showSubPipelines` in the settings.
- **Rebuilding a task resets the tasks after it** (JENKINS-30100). In a chain of jobs, the tasks downstream of a
  rebuilt task now show as not yet run for that pipeline, and a manual step after it is offered again from the new
  build, instead of keeping the results of the builds the old one led to. The aggregated pipeline still shows the
  newest build that reached each stage.
- **A running task links to the full console log** (JENKINS-63418). Running tasks of chained jobs and of Pipeline
  runs link to `<run>/consoleFull` instead of `<run>/console`, which Jenkins truncates for long logs; with the
  Pipeline Graph View plugin installed, stages still link to its console page.
- **A link to one pipeline run** (JENKINS-25891). `?component=N&run=B` opens the view on component N's pipeline
  started by its first job's build B, or on run B of a Pipeline job, even once newer runs have pushed it off the first
  page; a link icon beside each run's heading copies that address. `api/json` takes the same parameters.
- **Build parameters on each pipeline** (JENKINS-34362). With the new *Show build parameters* option
  (`showParameters`), each pipeline instance lists the parameters its first build ran with as `NAME=value`;
  sensitive values are masked as `********` in the page and in `api/json`.
- **A manual step asks for parameters** (JENKINS-32336). A manual step on a parameterized job opens a form
  prefilled from the upstream build and the job's defaults, and starts the build with what was typed, still part of
  the same pipeline instance.
- **`task` takes a description** (JENKINS-61682). `task(name: 'Deploy', description: '...') { ... }` shows the
  description under the task when *Show task descriptions* is on; `task('Deploy')` works as before.
- **Sorting by title descending** (JENKINS-39021), Z to A, so `V_2` comes before `V_1`.
- The Docker suite's controller starts again: `docker/casc.yaml` used dark-theme's removed `darkSystem` theme, and
  the Maven container gets a writable `/var/maven` for the hpi plugin's `~/.jenkins-hpl-map`.

### Version 1117+

1117 is a rewrite of the plugin on the Jenkins 2.555 LTS baseline and Java 21. Existing views, jobs and Job DSL
scripts keep working. Two changes can affect description templates, scripts and wall boards; read those first.

#### Behavior changes

**Task descriptions go through the markup formatter.** Descriptions produced by the *Delivery Pipeline
configuration* templates are rendered by the markup formatter configured under *Manage Jenkins → Security*, exactly
like job descriptions. With the default *Plain text* formatter, HTML in a template is shown as text. To keep using
HTML, configure a formatter that allows it, for example the OWASP Markup Formatter plugin with *Safe HTML*.

**The JSON contract and the action endpoints changed.** Anything that reads `<view>/api/json` or posts actions to
the view needs an update:

- Timestamps are epoch milliseconds instead of `yyyy-MM-dd'T'HH:mm:ss.SSS'Z'` strings; durations are milliseconds.
  The response carries `serverTime` for clock differences.
- Renamed fields: `triggeredBy` is `triggers`, `buildId` is `buildNumber`, `link` is `url`, `percentage` is
  `progress` (inside `status`), `manualStep` is `manual`, `testResults` is `tests`, `staticAnalysisResults` is
  `analysis`. Tasks also carry `jobFullName` and the caller's `permissions`; the view's display options come along
  as `settings`.
- The actions moved from `<view>/api/manualStep`, `api/rebuildStep`, `api/inputStep` and `api/abortBuild` to
  `<view>/manualStep`, `rebuild`, `proceedInput` and `abort`. They take the same `project`, `upstream` and `buildId`
  parameters, require POST with a crumb (1.x also accepted GET), and are refused when the view does not allow the
  action or the user lacks the permission: Build for manual steps and rebuilds, Cancel for aborts, and the input
  step's own submitter rule for `proceedInput`.

The full contract is documented in the `se.diabol.jenkins.pipeline.model` package.

#### Requirements

- Jenkins 2.555.3 or newer and Java 21; 2.555 is the first LTS line that requires Java 21.
- Required plugins are ones a fresh Jenkins installs with its suggested set (Pipeline: Job, Pipeline: API,
  Pipeline: Input Step, JUnit, Token Macro, Structs) plus Pipeline Graph Analysis, which the plugin manager installs
  alongside. Build Pipeline, Promoted Builds, Warnings Next Generation, Parameterized Trigger, Pipeline:
  Declarative and Pipeline Graph View are optional and activate when present.

#### Removed

Old views keep loading; these settings are read and ignored, without old-data entries.

- Custom CSS URLs and themes (`embeddedCss`, `fullScreenCss`, `theme`): the view follows the Jenkins theme, dark
  themes included.
- `showAvatars`, `linkRelative` and `linkToConsoleLog`: links are always relative to the Jenkins root, and running
  tasks always link to their console.
- The aggregated change log (`showAggregatedChanges`, `aggregatedChangesGroupingPattern`).
- The Dashboard View portlet.
- The *Delivery Pipeline View for Jenkins Pipelines* view type: a saved one becomes a Delivery Pipeline View with the
  same components when Jenkins loads it.

#### Deprecated

- The `task` Pipeline step. It still runs, its block still shows as a task, and it prints a reminder to use a nested
  `stage` instead. It will be removed in a later release.
- In Job DSL, `showAvatars`, `useTheme`, `useRelativeLinks` and `linkToConsoleLog` of `deliveryPipelineView` are
  deprecated and `allowAbort` is added (jenkinsci/job-dsl-plugin#2646).

#### New

- One view type for chains of jobs and for Pipeline jobs. Pipeline runs are read from the flow graph: every
  top-level stage is a stage, and the stages nested in it or else its parallel branches (declarative `parallel` and
  `matrix` included) are its tasks. No `task` step is needed.
- A *Delivery Pipeline manual step* post-build action (`deliveryPipelineManualStep` in Job DSL), so manual steps no
  longer need the Build Pipeline plugin. Build Pipeline's manual triggers are still recognised when it is installed.
- The configuration form keeps what is stored. The initial and final job of a component are selected by the job they
  name, whether stored as a full name, as Job DSL writes it, or relative to the view's folder, and the stored spelling
  is written back unchanged; a job that no longer exists stays in the field marked "(not found)". Saving a view
  without changing anything changes nothing. In 1.x the first job of the list silently replaced any stored name that
  was not spelled relative to the folder as soon as the view was saved from the form.
- Computed models are cached; a build or queue event drops only the models that show the job in question, and a
  job being created, reconfigured, renamed or deleted empties the cache, so many wall boards polling one view cost
  little more than one even on a busy controller. The system properties
  `se.diabol.jenkins.pipeline.cache.ModelCache.idleSeconds` (default 30) and `activeSeconds` (default 2) tune how
  long an idle and an active view may be served from the cache; they are read on every request, so they can be
  changed at runtime. The README's "Performance and caching" section explains when to change them.
- The JSON is exported once per model and viewer and served with an ETag; a poll that sends it back and
  finds nothing changed is answered with 304 Not Modified and no body.
- A page script without libraries or page globals that works under a Content-Security-Policy and follows the
  Jenkins theme. Stages are laid out by the longest path from the first stage, so arrows always point to the right.
- Actions are checked on the server against the view's settings and the user's permissions; buttons appear only for
  users who may use them.
- Pipeline runs can be run again with the same parameters from the button next to the run's heading. Declarative
  runs can also be restarted from any of their stages, from the button of the stage's task, through the "Restart
  from Stage" feature of the Pipeline: Declarative plugin when it is installed.
- Test results recorded by a `junit` step inside a stage or a parallel branch show on that task. Warnings Next
  Generation results of a Pipeline run belong to the run as a whole and show under the run's heading.
- Only the stages a Jenkinsfile declares are shown; the stages Declarative Pipeline generates around them
  ("Declarative: Checkout SCM", "Post Actions", "Tool Install") are left out, and test results recorded there, or
  anywhere outside the tasks shown, are listed under the run's heading. A run waiting in the queue is shown before it
  starts, laid out like the previous run. A task waiting at an input step with parameters links to the input page,
  since only that page can collect them; one without parameters is proceeded from the view.
- When the Pipeline Graph View plugin is installed (it is one of the plugins a fresh Jenkins suggests), every stage,
  nested stage and parallel branch links to its own log in that plugin's console page. Without it, a running stage
  links to the run's console and a finished one to the run.
- A Pipeline that starts other jobs with the `build` step shows the runs it started as part of the same pipeline:
  their stages follow the stage that started them, named "job: stage", with an arrow from that stage, and the runs
  they start in turn follow them; a started job that is not a Pipeline brings the chain of jobs downstream of it,
  and a chained job that triggers a Pipeline job, through the core build trigger, the Parameterized Trigger plugin
  or the Pipeline job's own "build after other projects" trigger, is followed into that run the same way, in
  components of chained jobs too. The `build` step part needs the Pipeline: Build Step plugin at version 539 or
  newer, which records the started runs. Everyone who can see the view sees every job the chain reaches, as with
  chains of jobs; acting on one still needs the permission on that job.
- The aggregated row is drawn for Pipeline components too: laid out like the newest run that completed its stages,
  each stage shows the newest run in which it ran, with that run's display name as the version.
- A component can name a multibranch project, or any folder: it becomes one pipeline per job inside, named
  "component / branch", the primary branch first.
- Every stage and every run carries its own status (`status` on stages and pipelines in the JSON). A stage whose
  own steps fail or go unstable outside its tasks shows it on its header, and a run that fails outside its stages
  on its heading.
- A Declarative stage skipped because an earlier stage failed shows as not built, like one skipped by a `when`
  condition; matrix cells are named by their axes, a stage inside a scripted parallel branch is shown as
  "branch: stage", a `parallel` nested inside a branch shows its inner branches as tasks, and a stage nested in a
  stage inside a branch is a task named after both, as "Linux: Unit"; matrix cells stay one task each. A run
  without any stage, as a scripted Pipeline of plain steps is, is shown as its parallel branches, or else as one
  task named after its job, with the run's status and test results. The Docker suite carries a corpus of
  Jenkinsfile shapes (`docker/jenkinsfiles/`) with the stages, tasks and statuses the view must show for each.
- A queued build says why it waits, as the queue puts it ("'agent' is offline", "Waiting for next available
  executor"), in amber in its task, and its duration is how long it has waited (`why` in `status`). A stage or a
  starting run whose `node` step waits for an executor is queued, with the same reason, instead of running.

#### Upgrading

Install the new version; no configuration change is needed. Then check description templates that use HTML (see
above) and update anything that reads the view's JSON. Upgrades from 1.4.2 and from 1.6 were exercised; the Docker
test controller under `docker/` reproduces the 1.4.2 exercise with `docker/upgrade.sh`.

Releases before 1117 are listed on the GitHub releases page.
