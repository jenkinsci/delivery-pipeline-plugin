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
import static se.diabol.jenkins.pipeline.PageTestSupport.body;
import static se.diabol.jenkins.pipeline.PageTestSupport.errorText;
import static se.diabol.jenkins.pipeline.PageTestSupport.jsClient;
import static se.diabol.jenkins.pipeline.PageTestSupport.render;
import static se.diabol.jenkins.pipeline.PageTestSupport.staticClient;
import static se.diabol.jenkins.pipeline.PageTestSupport.waitFor;

import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.Result;
import hudson.model.View;
import hudson.tasks.BuildTrigger;
import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import jenkins.model.Jenkins;
import net.sf.json.JSONObject;
import org.htmlunit.WebRequest;
import org.htmlunit.WebResponse;
import org.htmlunit.html.DomNode;
import org.htmlunit.html.HtmlPage;
import org.htmlunit.util.WebConnectionWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * JENKINS-34493: what the view shows to a user who may not read the jobs behind it. "insider" may read the jobs,
 * "outsider" may read Jenkins and the view but none of the jobs, and "stranger" may read Jenkins only.
 */
@WithJenkins
class ViewPermissionsTest {

    private JenkinsRule jenkins;
    private DeliveryPipelineView view;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        jenkins = rule;
        FreeStyleProject build = jenkins.createFreeStyleProject("secret-build");
        FreeStyleProject deploy = jenkins.createFreeStyleProject("secret-deploy");
        build.getPublishersList().add(new BuildTrigger(deploy.getName(), Result.SUCCESS));
        jenkins.getInstance().rebuildDependencyGraph();
        jenkins.buildAndAssertSuccess(build);
        jenkins.waitUntilNoActivity();
        view = new DeliveryPipelineView("Release");
        view.setComponentSpecs(List.of(new DeliveryPipelineView.ComponentSpec("Release", "secret-build", null, false)));
        view.setNoOfPipelines(1);
        jenkins.getInstance().addView(view);
        jenkins.getInstance().setSecurityRealm(jenkins.createDummySecurityRealm());
        jenkins.getInstance().setAuthorizationStrategy(new MockAuthorizationStrategy()
                .grant(Jenkins.READ).everywhere().to("insider", "outsider", "stranger")
                .grant(View.READ).everywhere().to("insider", "outsider")
                .grant(Item.READ).onItems(build, deploy).to("insider"));
    }

    private String json(String user) throws Exception {
        try (JenkinsRule.WebClient client = staticClient(jenkins).login(user)) {
            return body(jenkins, client, view.getViewUrl() + "api/json");
        }
    }

    private static int pipelinesIn(String json) {
        return JSONObject.fromObject(json).getJSONArray("components").getJSONObject(0).getJSONArray("pipelines").size();
    }

    @Test
    void anOutsiderSeesNoBuildsOfJobsTheyCannotRead() throws Exception {
        String json = json("outsider");
        assertThat(pipelinesIn(json), is(0));
        assertThat(json, not(containsString("secret-deploy")));
    }

    @Test
    void anOutsiderSeesNoBuildsEvenAfterAnInsiderHasLoadedTheView() throws Exception {
        assertThat("the insider sees the run", pipelinesIn(json("insider")), is(1));
        String json = json("outsider");
        assertThat("the model the insider loaded is not served to the outsider", pipelinesIn(json), is(0));
        assertThat(json, not(containsString("secret-deploy")));
    }

    @Test
    void anInsiderSeesTheBuildsEvenAfterAnOutsiderHasLoadedTheView() throws Exception {
        assertThat(pipelinesIn(json("outsider")), is(0));
        String json = json("insider");
        assertThat("the empty model the outsider loaded is not served to the insider", pipelinesIn(json), is(1));
        assertThat(json, containsString("secret-deploy"));
    }

    @Test
    void theViewIsHiddenFromAUserWhoCanReadNoneOfItsJobs() throws Exception {
        try (JenkinsRule.WebClient client = staticClient(jenkins).login("stranger")) {
            assertThat("the view is not listed", body(jenkins, client, "api/json?tree=views[name]"),
                    not(containsString("Release")));
            int status = client.getPage(new URL(jenkins.getURL(), view.getViewUrl() + "api/json"))
                    .getWebResponse().getStatusCode();
            assertThat("the view's model is refused", status, is(403));
        }
        try (JenkinsRule.WebClient client = staticClient(jenkins).login("insider")) {
            assertThat(body(jenkins, client, "api/json?tree=views[name]"), containsString("Release"));
        }
    }

    @Test
    void aBoardWhoseSessionHasEndedSaysSoAndOffersToSignInAgain() throws Exception {
        view.setUpdateInterval(1);
        try (JenkinsRule.WebClient client = jsClient(jenkins).login("insider")) {
            HtmlPage page = render(jenkins, client, view.getViewUrl());
            client.getCookieManager().clearCookies();  // what a controller restart does to the browser's session
            waitFor(() -> errorText(page).contains("session has ended"));
            assertThat(errorText(page), containsString("Your Jenkins session has ended, so this board stopped updating."));
            assertThat(errorText(page), containsString("This board is from "));
            DomNode action = page.querySelector(".dpp-error a.dpp-error-action");
            assertThat("the banner offers a reload", action == null ? "" : action.getTextContent(),
                    is("Reload to sign in again"));
            assertThat(page.querySelector(".dpp-error.dpp-error-retrying") == null, is(true));
        }
    }

    /** When the board asked for its model, in milliseconds, for each poll from here on. */
    private static List<Long> recordPolls(JenkinsRule.WebClient client) {
        List<Long> polls = Collections.synchronizedList(new ArrayList<>());
        new WebConnectionWrapper(client) {
            @Override
            public WebResponse getResponse(WebRequest request) throws IOException {
                if (request.getUrl().getPath().endsWith("/api/json")) {
                    polls.add(System.currentTimeMillis());
                }
                return super.getResponse(request);
            }
        };
        return polls;
    }

    private static List<Long> since(List<Long> polls, long start) {
        synchronized (polls) {
            return polls.stream().filter(time -> time >= start).toList();
        }
    }

    @Test
    void aBoardJenkinsRefusesPollsLessAndLessOftenUntilTheSessionIsBack() throws Exception {
        view.setUpdateInterval(1);
        try (JenkinsRule.WebClient client = jsClient(jenkins).login("insider")) {
            List<Long> polls = recordPolls(client);
            HtmlPage page = render(jenkins, client, view.getViewUrl());
            client.getCookieManager().clearCookies();
            waitFor(() -> errorText(page).contains("session has ended"));
            long refused = System.currentTimeMillis();
            // refused polls wait 1, 2 and 4 s: three in nine seconds, where an unchanged board polls nine times
            Thread.sleep(9000);
            List<Long> backingOff = since(polls, refused);
            assertThat("polls after the first refusal: " + backingOff, backingOff.size() <= 4, is(true));
            assertThat("polls after the first refusal: " + backingOff, backingOff.size() >= 2, is(true));
            long lastGap = backingOff.get(backingOff.size() - 1) - backingOff.get(backingOff.size() - 2);
            assertThat("the wait has grown past the interval: " + backingOff, lastGap >= 1800, is(true));
            assertThat(errorText(page), containsString("It checks again "));
            assertThat(errorText(page), not(containsString("every")));

            // signing in again elsewhere in the browser, then coming back to the tab: it checks at once
            try (JenkinsRule.WebClient other = staticClient(jenkins).login("insider")) {
                for (var cookie : other.getCookieManager().getCookies()) {
                    client.getCookieManager().addCookie(cookie);
                }
            }
            long back = System.currentTimeMillis();
            page.executeJavaScript("document.dispatchEvent(new Event('visibilitychange'))");
            waitFor(() -> errorText(page).isEmpty());
            assertThat("the banner clears once Jenkins answers", errorText(page), is(""));
            assertThat("coming back to the tab checked at once, not after the 8 s wait",
                    System.currentTimeMillis() - back < 4000, is(true));

            long recovered = System.currentTimeMillis();
            Thread.sleep(4000);
            List<Long> normal = since(polls, recovered);
            assertThat("polls back at the 1 s interval: " + normal, normal.size() >= 3, is(true));
        }
    }
}
