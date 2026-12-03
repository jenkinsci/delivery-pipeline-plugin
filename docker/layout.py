#!/usr/bin/env python3
"""Checks the geometry of the boards in a real browser, where HtmlUnit cannot: what the test suite cannot measure.

Runs inside the playwright service of docker/docker-compose.yml as docker/run.sh layout, after docker/run.sh validate
has built the chains. Fails, listing every offender, when

  JENKINS-62159  a panel below a task (description, tests, warnings, promotions: div.infoPanelOuter) is not centred
                 in its stage: its gap to the stage's left edge and to its right edge differ by more than a pixel.
                 The counts of a Pipeline run as a whole (div.pipeline-tests, div.pipeline-analysis) sit beside the
                 run's heading, outside any stage, and are not measured.
  arrows         an arrow between stages (svg path.relation) does not end at a stage's anchor, 2px left of the
                 stage and 37px below its top: checked as drawn, and again once a failed poll has put the error
                 banner above the stages, which pushes them down under the arrows unless they are redrawn.
"""
import os
import sys
import urllib.parse
from playwright.sync_api import sync_playwright

URL = os.environ.get('JENKINS_URL', 'http://jenkins:8080').rstrip('/')
USER = os.environ.get('JENKINS_USER', 'admin')
PASSWORD = os.environ.get('JENKINS_PASSWORD', 'admin')

# the views whose tasks carry panels: a description and test results (Simple), and the Pipeline runs
VIEWS = ['Simple', 'Fan-out', 'Pipelines']
TOLERANCE = 1

PANEL_GAPS = """() => Array.from(document.querySelectorAll('div.infoPanelOuter'))
        .filter(panel => panel.parentElement.querySelector(':scope > .stage-task'))
        .map(panel => {
    const stage = panel.parentElement.getBoundingClientRect();
    const box = panel.getBoundingClientRect();
    const task = panel.parentElement.querySelector(':scope > .stage-task');
    const taskBox = task.getBoundingClientRect();
    return {
        text: panel.innerText.trim().split('\\n')[0].slice(0, 40),
        left: box.left - stage.left,
        right: stage.right - box.right,
        taskLeft: taskBox ? taskBox.left - stage.left : null,
        taskRight: taskBox ? stage.right - taskBox.right : null,
    };
})"""

ARROW_ENDS = """() => {
    const anchors = Array.from(document.querySelectorAll('div.stage:not(.hide)')).map(stage => {
        const box = stage.getBoundingClientRect();
        return [box.left - 2, box.top + 37];
    });
    return Array.from(document.querySelectorAll('svg.pipeline-connectors')).flatMap(svg => {
        const origin = svg.getBoundingClientRect();
        return Array.from(svg.querySelectorAll('path.relation')).map(path => {
            const points = path.getAttribute('d').match(/-?[0-9.]+,-?[0-9.]+/g);
            const [x, y] = points[points.length - 1].split(',').map(Number);
            const end = [origin.left + x, origin.top + y];
            const off = Math.min(...anchors.map(a => Math.hypot(a[0] - end[0], a[1] - end[1])));
            return {end: end.map(Math.round), off: off};
        });
    });
}"""


def arrows(page, where):
    """Every arrow ends at a stage's anchor; returns how many were measured."""
    ends = page.evaluate(ARROW_ENDS)
    for end in ends:
        if end['off'] > TOLERANCE:
            failures.append(f"{where}: an arrow ends at {end['end']}, {end['off']:.1f}px from any stage")
    return len(ends)


def login(page):
    page.goto(URL + '/login')
    page.fill('input[name="j_username"]', USER)
    page.fill('input[name="j_password"]', PASSWORD)
    page.click('button[name="Submit"], input[name="Submit"]')
    page.wait_for_load_state('networkidle')


def settle(page):
    page.wait_for_selector('.pipeline-component, .dpp-message a', timeout=60000)
    page.wait_for_timeout(1500)


failures = []
checked = 0
checked_arrows = 0
with sync_playwright() as p:
    browser = p.chromium.launch()
    for name, viewport, suffix in (('desktop', {'width': 1440, 'height': 900}, ''),
                                   ('full screen', {'width': 1440, 'height': 900}, '?fullscreen=true'),
                                   ('phone', {'width': 430, 'height': 932}, '')):
        context = browser.new_context(viewport=viewport)
        page = context.new_page()
        login(page)
        for view in VIEWS:
            page.goto(f'{URL}/job/demo/view/{urllib.parse.quote(view)}/{suffix}')
            settle(page)
            for gap in page.evaluate(PANEL_GAPS):
                checked += 1
                where = f"{view} ({name}) panel '{gap['text']}'"
                if abs(gap['left'] - gap['right']) > TOLERANCE:
                    failures.append(f"{where}: {gap['left']:.1f}px from the left of its stage, "
                                    f"{gap['right']:.1f}px from the right")
                if gap['taskLeft'] is not None and abs(gap['left'] - gap['taskLeft']) > TOLERANCE:
                    failures.append(f"{where}: starts {gap['left']:.1f}px in, its task {gap['taskLeft']:.1f}px")
                if gap['taskRight'] is not None and abs(gap['right'] - gap['taskRight']) > TOLERANCE:
                    failures.append(f"{where}: ends {gap['right']:.1f}px short, its task {gap['taskRight']:.1f}px")
            checked_arrows += arrows(page, f'{view} ({name})')
        if name == 'desktop':
            # a poll that fails (a 403 once a restart has ended the session) shows the banner above the stages
            page.goto(f'{URL}/job/demo/view/Simple/')
            settle(page)
            page.route('**/api/json?page=*', lambda route: route.fulfill(status=403, body='Forbidden'))
            page.wait_for_selector('.dpp-error:not([hidden])', timeout=90000)
            page.wait_for_timeout(500)
            checked_arrows += arrows(page, 'Simple (error banner shown)')
            banner = page.inner_text('.dpp-error')
            if (not banner.startswith('Your Jenkins session has ended') or 'Reload to sign in again' not in banner
                    or 'It checks again' not in banner or 'every' in banner):
                failures.append(f'Simple: a 403 for an anonymous request says {banner!r}')
            page.unroute('**/api/json?page=*')
            page.route('**/api/json?page=*', lambda route: route.fulfill(status=503, body='Service Unavailable'))
            page.wait_for_selector('.dpp-error.dpp-error-retrying', timeout=90000)
            banner = page.inner_text('.dpp-error')
            if not banner.startswith('Jenkins is not answering (503') or 'trying again every' not in banner:
                failures.append(f'Simple: a 503 says {banner!r}')
            page.unroute('**/api/json?page=*')
            page.wait_for_selector('.dpp-error[hidden]', state='attached', timeout=90000)
            page.wait_for_timeout(500)
            checked_arrows += arrows(page, 'Simple (error banner gone)')
        context.close()
    browser.close()

print(f'checked {checked} panels, {checked_arrows} arrows')
if checked_arrows == 0:
    print('no arrows on the boards: run docker/run.sh validate first, which builds the chains')
    sys.exit(1)
if checked == 0:
    print('no panels on the boards: run docker/run.sh validate first, which builds the chains')
    sys.exit(1)
for failure in failures:
    print('FAIL', failure)
sys.exit(1 if failures else 0)
