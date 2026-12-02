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
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static se.diabol.jenkins.pipeline.PageTestSupport.body;
import static se.diabol.jenkins.pipeline.PageTestSupport.jsClient;
import static se.diabol.jenkins.pipeline.PageTestSupport.render;
import static se.diabol.jenkins.pipeline.PageTestSupport.staticClient;
import static se.diabol.jenkins.pipeline.PageTestSupport.texts;

import hudson.model.FreeStyleProject;
import hudson.model.ParametersAction;
import hudson.model.ParametersDefinitionProperty;
import hudson.model.PasswordParameterDefinition;
import hudson.model.PasswordParameterValue;
import hudson.model.StringParameterDefinition;
import hudson.model.StringParameterValue;
import java.util.List;
import org.htmlunit.html.HtmlPage;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import se.diabol.jenkins.pipeline.model.Component;
import se.diabol.jenkins.pipeline.model.Parameter;
import se.diabol.jenkins.pipeline.model.Pipeline;

/** The parameters a pipeline ran with, on its heading when the view shows them, sensitive values masked, #227. */
@WithJenkins
class PipelineParametersTest {

    private static final String SECRET = "s3cr3t-value";

    private JenkinsRule jenkins;
    private FreeStyleProject build;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        jenkins = rule;
        build = jenkins.createFreeStyleProject("build");
        build.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("VERSION", "1.0", ""),
                new PasswordParameterDefinition("TOKEN", "default", "")));
        jenkins.assertBuildStatusSuccess(build.scheduleBuild2(0, new ParametersAction(
                new StringParameterValue("VERSION", "2.5"), new PasswordParameterValue("TOKEN", SECRET))));
    }

    @Test
    void aSensitiveValueIsMaskedInTheModel() {
        Parameter password = Parameter.of(new PasswordParameterValue("TOKEN", SECRET));
        assertThat(password.value(), is(Parameter.MASK));
        assertThat(password.sensitive(), is(true));
        Parameter plain = Parameter.of(new StringParameterValue("VERSION", "2.5"));
        assertThat(plain.value(), is("2.5"));
        assertThat(plain.sensitive(), is(false));
    }

    @Test
    void theModelCarriesTheParametersOnlyWhenTheViewShowsThem() throws Exception {
        DeliveryPipelineView view = PageTestSupport.view(jenkins, "Params", "build");
        assertThat(pipeline(view).parameters(), is(empty()));
        view.setShowParameters(true);
        assertThat(pipeline(view).parameters(), contains(new Parameter("VERSION", "2.5", false),
                new Parameter("TOKEN", Parameter.MASK, true)));
    }

    @Test
    void aPipelineJobsRunCarriesItsParametersToo() throws Exception {
        WorkflowJob flow = jenkins.getInstance().createProject(WorkflowJob.class, "flow");
        flow.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("TARGET", "dev", "")));
        flow.setDefinition(new CpsFlowDefinition("stage('Build') { echo \"to ${params.TARGET}\" }", true));
        jenkins.assertBuildStatusSuccess(flow.scheduleBuild2(0, new ParametersAction(
                new StringParameterValue("TARGET", "prod"))));
        DeliveryPipelineView view = PageTestSupport.view(jenkins, "FlowParams", "flow");
        view.setShowParameters(true);
        assertThat(pipeline(view).parameters(), contains(new Parameter("TARGET", "prod", false)));
    }

    @Test
    void theApiAndThePageShowTheParametersWithThePasswordMasked() throws Exception {
        DeliveryPipelineView view = PageTestSupport.view(jenkins, "Shown", "build");
        view.setShowParameters(true);
        try (JenkinsRule.WebClient client = staticClient(jenkins)) {
            String json = body(jenkins, client, view.getViewUrl() + "api/json");
            assertThat(json, containsString("\"showParameters\":true"));
            assertThat(json, containsString("\"name\":\"VERSION\""));
            assertThat(json, containsString("\"value\":\"2.5\""));
            assertThat(json, containsString("\"value\":\"" + Parameter.MASK + "\""));
            assertThat("the password never reaches the browser", json, not(containsString(SECRET)));
        }
        try (JenkinsRule.WebClient client = jsClient(jenkins)) {
            HtmlPage page = render(jenkins, client, view.getViewUrl());
            assertThat(texts(page, ".pipeline-parameter"), contains("VERSION=2.5", "TOKEN=" + Parameter.MASK));
            assertThat(page.querySelector(".parameter-sensitive").asNormalizedText(), is(Parameter.MASK));
            assertThat(page.asNormalizedText(), not(containsString(SECRET)));
        }
    }

    @Test
    void thePageShowsNoParametersWhenTheOptionIsOff() throws Exception {
        DeliveryPipelineView view = PageTestSupport.view(jenkins, "Hidden", "build");
        try (JenkinsRule.WebClient client = jsClient(jenkins)) {
            HtmlPage page = render(jenkins, client, view.getViewUrl());
            assertThat(page.querySelector(".pipeline-parameters"), nullValue());
        }
    }

    @Test
    void theOptionSurvivesTheConfigureForm() throws Exception {
        DeliveryPipelineView view = PageTestSupport.view(jenkins, "Configured", "build");
        view.setShowParameters(true);
        try (JenkinsRule.WebClient client = jenkins.createWebClient()) {
            jenkins.submit(client.getPage(view, "configure").getFormByName("viewConfig"));
        }
        assertThat(((DeliveryPipelineView) jenkins.getInstance().getView("Configured")).isShowParameters(), is(true));
    }

    private static Pipeline pipeline(DeliveryPipelineView view) {
        List<Component> components = view.getComponents();
        return components.get(0).pipelines().get(0);
    }
}
