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
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static se.diabol.jenkins.pipeline.PageTestSupport.jsClient;
import static se.diabol.jenkins.pipeline.PageTestSupport.render;
import static se.diabol.jenkins.pipeline.PageTestSupport.staticClient;
import static se.diabol.jenkins.pipeline.PageTestSupport.view;
import static se.diabol.jenkins.pipeline.PageTestSupport.waitFor;

import hudson.model.Cause;
import hudson.model.ChoiceParameterDefinition;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.ParametersAction;
import hudson.model.ParametersDefinitionProperty;
import hudson.model.PasswordParameterDefinition;
import hudson.model.PasswordParameterValue;
import hudson.model.StringParameterDefinition;
import hudson.model.StringParameterValue;
import hudson.model.View;
import hudson.util.Secret;
import java.net.URL;
import jenkins.model.Jenkins;
import org.htmlunit.HttpMethod;
import org.htmlunit.WebRequest;
import org.htmlunit.html.HtmlElement;
import org.htmlunit.html.HtmlInput;
import org.htmlunit.html.HtmlPage;
import org.htmlunit.html.HtmlSelect;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** A manual step on a parameterized job opens a prefilled form and starts the build with what was typed, #210. */
@WithJenkins
class ManualStepParametersTest {

    private static final String SECRET = "upstream-s3cr3t";

    private JenkinsRule jenkins;
    private FreeStyleProject build;
    private FreeStyleProject deploy;
    private FreeStyleBuild upstream;
    private DeliveryPipelineView view;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        jenkins = rule;
        build = jenkins.createFreeStyleProject("build");
        deploy = jenkins.createFreeStyleProject("deploy");
        build.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("VERSION", "1.0"),
                new PasswordParameterDefinition("TOKEN", "default-token", "")));
        deploy.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("VERSION", "unset"),
                new ChoiceParameterDefinition("TARGET", new String[] {"production", "staging", "qa"}, "Where to"),
                new PasswordParameterDefinition("TOKEN", "default-token", "")));
        build.getPublishersList().add(new ManualStepTrigger("deploy"));
        jenkins.getInstance().rebuildDependencyGraph();
        upstream = jenkins.assertBuildStatusSuccess(build.scheduleBuild2(0, new ParametersAction(
                new StringParameterValue("VERSION", "2.0"), new PasswordParameterValue("TOKEN", SECRET))));
        jenkins.waitUntilNoActivity();
        view = view(jenkins, "Manual", "build");
        view.setAllowManualTriggers(true);
    }

    @Test
    void theFormIsPrefilledAndTheTypedValueReachesTheBuildWhichKeepsItsUpstreamCause() throws Exception {
        try (JenkinsRule.WebClient client = jsClient(jenkins)) {
            HtmlPage page = render(jenkins, client, view.getViewUrl());
            ((HtmlElement) page.querySelector(".task-manual")).click();
            waitFor(() -> page.querySelector(".dpp-parameters-form") != null);
            HtmlInput version = page.querySelector("input[name='value.VERSION']");
            assertThat("prefilled from the upstream build", version.getValue(), is("2.0"));
            HtmlSelect target = page.querySelector("select[name='value.TARGET']");
            assertThat("prefilled with the default", target.getSelectedOptions().get(0).getValueAttribute(), is("production"));
            HtmlInput token = page.querySelector("input[name='value.TOKEN']");
            assertThat("a password is never prefilled", token.getValue(), is(""));
            assertThat(page.asXml(), not(containsString(SECRET)));
            target.setSelectedAttribute("staging", true);
            version.setValue("2.1");
            ((HtmlElement) page.querySelector(".dpp-parameters-submit")).click();
            waitFor(() -> deploy.getLastBuild() != null || !jenkins.getInstance().getQueue().isEmpty());
        }
        jenkins.waitUntilNoActivity();
        FreeStyleBuild downstream = deploy.getLastBuild();
        assertThat("submitting the form built the manual step", downstream, notNullValue());
        ParametersAction parameters = downstream.getAction(ParametersAction.class);
        assertThat(parameters.getParameter("VERSION").getValue(), is("2.1"));
        assertThat(parameters.getParameter("TARGET").getValue(), is("staging"));
        assertThat("an empty password keeps the upstream value",
                ((Secret) parameters.getParameter("TOKEN").getValue()).getPlainText(), is(SECRET));
        Cause.UpstreamCause cause = downstream.getCause(Cause.UpstreamCause.class);
        assertThat("the build still belongs to the pipeline", cause, notNullValue());
        assertThat(cause.getUpstreamProject(), is("build"));
        assertThat(cause.getUpstreamBuild(), is(upstream.getNumber()));
    }

    @Test
    void theFormEndpointNeverSendsTheUpstreamPassword() throws Exception {
        try (JenkinsRule.WebClient client = staticClient(jenkins)) {
            String json = PageTestSupport.body(jenkins, client,
                    view.getViewUrl() + "manualStepParameters?project=deploy&upstream=build&buildId=1");
            assertThat(json, containsString("\"editable\":true"));
            assertThat(json, containsString("\"value\":\"2.0\""));
            assertThat(json, containsString("\"type\":\"choice\""));
            assertThat(json, not(containsString(SECRET)));
            assertThat(json, not(containsString("default-token")));
        }
    }

    @Test
    void aPostedValueStartsTheBuildAndAnUnknownChoiceIsRefused() throws Exception {
        try (JenkinsRule.WebClient client = staticClient(jenkins)) {
            assertThat(post(client, true, "value.TARGET=nowhere"), is(400));
            assertThat(post(client, true, "value.TARGET=qa"), is(200));
        }
        jenkins.waitUntilNoActivity();
        assertThat(deploy.getBuilds().size(), is(1));
        assertThat(deploy.getLastBuild().getAction(ParametersAction.class).getParameter("TARGET").getValue(), is("qa"));
    }

    @Test
    void aPostWithoutACrumbOrWithoutBuildPermissionIsRefused() throws Exception {
        jenkins.getInstance().setSecurityRealm(jenkins.createDummySecurityRealm());
        jenkins.getInstance().setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ, View.READ, Item.READ).everywhere().to("reader", "builder")
                .grant(Item.BUILD).everywhere().to("builder"));
        try (JenkinsRule.WebClient client = staticClient(jenkins).login("builder")) {
            assertThat("no crumb, no build", post(client, false, "value.TARGET=qa"), is(403));
        }
        try (JenkinsRule.WebClient client = staticClient(jenkins).login("reader")) {
            assertThat("the form is for users who may build", client.getPage(new URL(jenkins.getURL(), view.getViewUrl()
                    + "manualStepParameters?project=deploy&upstream=build&buildId=1")).getWebResponse().getStatusCode(), is(403));
            assertThat(post(client, true, "value.TARGET=qa"), is(403));
        }
        jenkins.waitUntilNoActivity();
        assertThat(deploy.getBuilds().size(), is(0));
    }

    private int post(JenkinsRule.WebClient client, boolean crumb, String values) throws Exception {
        WebRequest request = new WebRequest(new URL(jenkins.getURL(), view.getViewUrl()
                + "manualStep?project=deploy&upstream=build&buildId=" + upstream.getNumber() + "&" + values), HttpMethod.POST);
        if (crumb) {
            client.addCrumb(request);
        }
        return client.getPage(request).getWebResponse().getStatusCode();
    }
}
