/*
 * Delivery Pipeline view: polls the view's api/json and renders the pipelines.
 *
 * Plain DOM, fetch and SVG. Everything the server sends becomes a text node or an attribute value; the one thing
 * rendered as HTML is the task description, which the server has already passed through the Jenkins markup
 * formatter. The script reads all it needs from the .dpp-view element's data attributes and uses no page globals.
 *
 * Syntax stays at ES2015 without classes, rest parameters or optional chaining so that the HtmlUnit based tests can
 * run it.
 */
(function () {
    'use strict';

    var REQUEST_TIMEOUT = 60000;
    var REFUSED_BACKOFF_CAP = 300000;  // after refusals the polls slow down to one every five minutes at most
    var CONNECTOR_STUB = 25;
    var CONNECTOR_GAP = 2;
    var CONNECTOR_ANCHOR_OFFSET = 37;
    var PAGE_WINDOW = 10;
    var viewCount = 0;

    /* ------------------------------------------------------------------ statuses outside tasks */

    // how bad a status is; only these can be worse than what the tasks of a stage or run already show
    var BADNESS = {UNSTABLE: 1, CANCELLED: 2, FAILED: 3};
    var OUTCOME = {UNSTABLE: ['went unstable', 'Unstable'], CANCELLED: ['was aborted', 'Aborted'], FAILED: ['failed', 'Failed']};

    function badness(status) {
        return status && BADNESS[status.type] ? BADNESS[status.type] : 0;
    }

    function worstBadness(tasks) {
        var worst = 0;
        (tasks || []).forEach(function (task) {
            worst = Math.max(worst, badness(task.status));
        });
        return worst;
    }

    /* ------------------------------------------------------------------ DOM helpers */

    function append(node, children) {
        if (children === null || children === undefined || children === false) {
            return;
        }
        if (Array.isArray(children)) {
            children.forEach(function (child) {
                append(node, child);
            });
            return;
        }
        if (typeof children === 'object' && children.nodeType !== undefined) {
            node.appendChild(children);
            return;
        }
        node.appendChild(document.createTextNode(String(children)));
    }

    function el(tag, attributes, children) {
        var node = document.createElement(tag);
        if (attributes) {
            Object.keys(attributes).forEach(function (name) {
                var value = attributes[name];
                if (value !== null && value !== undefined && value !== false) {
                    node.setAttribute(name, String(value));
                }
            });
        }
        append(node, children);
        return node;
    }

    function svgEl(tag, attributes) {
        var node = document.createElementNS('http://www.w3.org/2000/svg', tag);
        if (attributes) {
            Object.keys(attributes).forEach(function (name) {
                node.setAttribute(name, String(attributes[name]));
            });
        }
        return node;
    }

    function clear(node) {
        node.replaceChildren();
    }

    function multiline(value) {
        var fragment = document.createDocumentFragment();
        String(value === null || value === undefined ? '' : value).split(/\r?\n/).forEach(function (line, index) {
            if (index > 0) {
                fragment.appendChild(el('br'));
            }
            fragment.appendChild(document.createTextNode(line));
        });
        return fragment;
    }

    /** A name reduced to characters that are safe in a class name, so that stages can be styled by name. */
    function cssIdentifier(value) {
        return String(value).replace(/[^A-Za-z0-9_-]/g, '_');
    }

    /* ------------------------------------------------------------------ icons, drawn in currentColor */

    function icon(name, label) {
        var svg = svgEl('svg', {class: 'dpp-icon dpp-icon-' + name, viewBox: '0 0 24 24', width: '16', height: '16',
            role: 'img', 'aria-label': label, focusable: 'false'});
        var title = svgEl('title');
        title.appendChild(document.createTextNode(label));
        svg.appendChild(title);
        var stroke = {fill: 'none', stroke: 'currentColor', 'stroke-width': '2', 'stroke-linecap': 'round',
            'stroke-linejoin': 'round'};
        if (name === 'clock') {
            svg.appendChild(svgEl('circle', {cx: '12', cy: '12', r: '9', fill: 'none', stroke: 'currentColor', 'stroke-width': '2'}));
            svg.appendChild(svgEl('path', Object.assign({d: 'M12 7v5l3 3'}, stroke)));
        } else if (name === 'play') {
            svg.appendChild(svgEl('path', {d: 'M7 4l13 8-13 8z', fill: 'currentColor'}));
        } else if (name === 'rebuild') {
            svg.appendChild(svgEl('path', Object.assign({d: 'M20 12a8 8 0 1 1-2.3-5.7'}, stroke)));
            svg.appendChild(svgEl('path', {d: 'M20 3v5h-5z', fill: 'currentColor'}));
        } else if (name === 'stop') {
            svg.appendChild(svgEl('rect', {x: '5', y: '5', width: '14', height: '14', rx: '2', fill: 'currentColor'}));
        } else if (name === 'link') {
            svg.appendChild(svgEl('path', Object.assign({d: 'M10 14a4 4 0 0 0 5.7 0l3-3a4 4 0 0 0-5.7-5.7l-1 1'}, stroke)));
            svg.appendChild(svgEl('path', Object.assign({d: 'M14 10a4 4 0 0 0-5.7 0l-3 3a4 4 0 0 0 5.7 5.7l1-1'}, stroke)));
        } else if (name === 'input') {
            svg.appendChild(svgEl('path', Object.assign({d: 'M4 12h12M11 6l6 6-6 6'}, stroke)));
            svg.appendChild(svgEl('path', Object.assign({d: 'M20 4v16'}, stroke)));
        }
        return svg;
    }

    /* ------------------------------------------------------------------ dates and durations */

    function pad(number) {
        return (number < 10 ? '0' : '') + number;
    }

    function formatAbsolute(date) {
        return date.getFullYear() + '-' + pad(date.getMonth() + 1) + '-' + pad(date.getDate())
            + ' ' + pad(date.getHours()) + ':' + pad(date.getMinutes()) + ':' + pad(date.getSeconds());
    }

    function formatRelative(date, now) {
        var seconds = Math.round((date.getTime() - now.getTime()) / 1000);
        var past = seconds <= 0;
        var abs = Math.abs(seconds);
        var phrase;
        if (abs < 45) {
            phrase = 'a few seconds';
        } else if (abs < 90) {
            phrase = 'a minute';
        } else if (abs < 45 * 60) {
            phrase = Math.round(abs / 60) + ' minutes';
        } else if (abs < 90 * 60) {
            phrase = 'an hour';
        } else if (abs < 22 * 3600) {
            phrase = Math.round(abs / 3600) + ' hours';
        } else if (abs < 36 * 3600) {
            phrase = 'a day';
        } else if (abs < 26 * 86400) {
            phrase = Math.round(abs / 86400) + ' days';
        } else if (abs < 45 * 86400) {
            phrase = 'a month';
        } else if (abs < 320 * 86400) {
            phrase = Math.round(abs / (30.4 * 86400)) + ' months';
        } else if (abs < 548 * 86400) {
            phrase = 'a year';
        } else {
            phrase = Math.round(abs / (365 * 86400)) + ' years';
        }
        return past ? phrase + ' ago' : 'in ' + phrase;
    }

    function formatDate(millis, absolute) {
        if (!millis) {
            return '';
        }
        var date = new Date(millis);
        return absolute ? formatAbsolute(date) : formatRelative(date, new Date());
    }

    function formatDuration(millis) {
        var seconds = Math.floor(Math.max(0, millis) / 1000);
        var minutes = Math.floor(seconds / 60);
        var hours = Math.floor(minutes / 60);
        seconds = seconds % 60;
        minutes = minutes % 60;
        return (hours ? hours + ' h ' : '') + (hours || minutes ? minutes + ' min ' : '') + seconds + ' sec';
    }

    /* ------------------------------------------------------------------ requests */

    function encodeForm(params) {
        return Object.keys(params).map(function (name) {
            var value = params[name];
            return encodeURIComponent(name) + '=' + encodeURIComponent(value === null || value === undefined ? '' : String(value));
        }).join('&');
    }

    function currentQuery() {
        var result = {page: 1, component: 1, run: 0};
        var params = new URLSearchParams(window.location.search);
        ['page', 'component', 'run'].forEach(function (name) {
            var value = parseInt(params.get(name) || '', 10);
            if (!isNaN(value) && value > 0) {
                result[name] = value;
            }
        });
        return result;
    }

    /* ------------------------------------------------------------------ the view */

    function View(root) {
        var data = root.dataset;
        this.root = root;
        this.index = viewCount++;
        this.viewUrl = data.viewUrl;
        this.rootUrl = data.rootUrl || '';
        this.fullscreen = data.fullscreen === 'true';
        this.crumbField = data.crumbField;
        this.crumbValue = data.crumbValue;
        this.errorDiv = root.querySelector('.dpp-error');
        this.messageDiv = root.querySelector('.dpp-message');
        this.consolidatedDiv = root.querySelector('.dpp-consolidated');
        this.columnsDiv = root.querySelector('.dpp-columns');
        this.clockOffset = 0;
        var query = currentQuery();
        this.page = query.page;
        this.component = query.component;
        this.run = query.run;  // when set, the view shows only this run of the component: ?component=N&run=B
        this.settings = {noOfColumns: 1, updateInterval: 5};
        this.lastRendered = null;
        this.lastUpdate = null;  // when a poll last brought the board up to date
        this.relations = [];
        this.liveTasks = [];
        this.openSubPipeline = null;  // the key of the stage whose sub-pipeline is open; one at a time
        this.timer = null;
        this.refusals = 0;  // polls Jenkins refused (401/403) in a row; each one doubles the wait before the next
    }

    View.prototype.start = function () {
        var self = this;
        this.root.addEventListener('click', function (event) {
            self.onClick(event);
        });
        this.root.addEventListener('keydown', function (event) {
            if ((event.key === 'Enter' || event.key === ' ') && event.target.dataset
                && event.target.dataset.action === 'sub-pipeline') {
                event.preventDefault();
                self.toggleSubPipeline(event.target.dataset.key);
            }
        });
        window.addEventListener('resize', function () {
            self.drawConnectors();
        });
        document.addEventListener('visibilitychange', function () {
            // someone is looking again: a board backing off after refusals checks now rather than minutes from now
            if (!document.hidden && self.refusals > 0) {
                window.clearTimeout(self.timer);
                self.poll();
            }
        });
        this.poll();
    };

    View.prototype.url = function (relative) {
        return this.rootUrl + '/' + relative;
    };

    View.prototype.apiUrl = function () {
        return this.url(this.viewUrl + 'api/json?page=' + this.page + '&component=' + this.component
            + (this.run ? '&run=' + this.run : '') + '&fullscreen=' + this.fullscreen);
    };

    /** The wait before the next poll: the update interval, doubled for each refusal in a row after the first. */
    View.prototype.pollDelay = function () {
        var interval = Math.max(1, this.settings.updateInterval) * 1000;
        if (this.refusals <= 1) {
            return interval;
        }
        var cap = Math.max(interval, REFUSED_BACKOFF_CAP);
        return Math.min(cap, interval * Math.pow(2, Math.min(this.refusals - 1, 30)));
    };

    View.prototype.schedule = function () {
        var self = this;
        window.clearTimeout(this.timer);
        this.nextPollAt = Date.now() + this.pollDelay();
        this.timer = window.setTimeout(function () {
            self.poll();
        }, this.nextPollAt - Date.now());
    };

    /** Whether Jenkins refused the poll for who sent it: polling again soon would only be refused again. */
    function refused(error) {
        return !!error && (error.status === 401 || error.status === 403);
    }

    View.prototype.poll = function () {
        var self = this;
        if (document.hidden) {
            this.schedule();
            return;
        }
        var controller = typeof AbortController === 'function' ? new AbortController() : null;
        var timeout = controller ? window.setTimeout(function () {
            controller.abort();
        }, REQUEST_TIMEOUT) : null;
        var request = {credentials: 'same-origin', cache: 'no-store', headers: {Accept: 'application/json'}};
        if (this.etag) {
            request.headers['If-None-Match'] = this.etag;
        }
        if (controller) {
            request.signal = controller.signal;
        }
        fetch(this.apiUrl(), request).then(function (response) {
            if (response.status === 304) {
                return null;  // nothing changed since the last poll
            }
            if (!response.ok) {
                var failure = new Error(response.status + (response.statusText ? ' ' + response.statusText : ''));
                failure.status = response.status;
                // Jenkins names who it took the request to be from when it refuses it: anonymous once the session is gone
                failure.user = response.headers.get('X-You-Are-Authenticated-As');
                throw failure;
            }
            self.etag = response.headers.get('ETag');
            return response.json();
        }).then(function (data) {
            window.clearTimeout(timeout);
            self.refusals = 0;
            if (data === null) {
                self.unchanged();
            } else {
                self.refresh(data);
            }
            self.schedule();
        }).catch(function (error) {
            window.clearTimeout(timeout);
            self.refusals = refused(error) ? self.refusals + 1 : 0;
            self.schedule();
            var problem = self.pollProblem(error);
            self.showError(problem.text, problem);
        });
    };

    /** The time of the last update the board shows, as a clock time, or that it has not loaded at all. */
    View.prototype.staleSince = function () {
        if (!this.lastUpdate) {
            return 'This board has not loaded yet';
        }
        return 'This board is from ' + clockTime(new Date(this.lastUpdate));
    };

    function clockTime(date) {
        try {
            return date.toLocaleTimeString([], {hour: 'numeric', minute: '2-digit'});
        } catch (e) {
            return date.toTimeString().slice(0, 5);
        }
    }

    /** When the next poll is due, for a banner over a board that backs off: a clock time, since the wait grows. */
    View.prototype.nextCheck = function () {
        return 'It checks again ' + (this.nextPollAt - Date.now() < 60000 ? 'in under a minute'
            : 'at ' + clockTime(new Date(this.nextPollAt)));
    };

    /**
     * What a failed poll means for whoever looks at the board: whether it is still current, why not, and what to do.
     * Returns the text, whether the board keeps trying by itself (retrying) and whether a reload is what helps.
     */
    View.prototype.pollProblem = function (error) {
        var status = error && error.status;
        var stale = this.staleSince();
        var every = 'trying again every ' + Math.max(1, this.settings.updateInterval) + ' s';
        if (status === 401 || (status === 403 && (!error.user || error.user === 'anonymous'))) {
            return {text: 'Your Jenkins session has ended, so this board stopped updating. ' + stale + '. '
                + this.nextCheck() + '.', reload: 'Reload to sign in again'};
        }
        if (status === 403) {
            return {text: 'You (' + error.user + ') may no longer read this view, so this board stopped updating. '
                + stale + '. ' + this.nextCheck() + '.'};
        }
        if (status === 502 || status === 503 || status === 504) {
            return {text: 'Jenkins is not answering (' + error.message + '), most likely a restart. ' + stale + '; '
                + every + '.', retrying: true};
        }
        if (!status) {
            var reason = error && error.name === 'AbortError'
                ? 'the request timed out after ' + Math.round(REQUEST_TIMEOUT / 1000) + ' s'
                : (error && error.message ? error.message : 'no answer');
            return {text: 'Cannot reach Jenkins: ' + reason + '. ' + stale + '; ' + every + '.', retrying: true};
        }
        return {text: 'Jenkins answered ' + error.message + ' to the board\'s update, so it stopped updating. '
            + stale + '.', link: {text: 'Open the response', href: this.apiUrl()}};
    };

    /**
     * Shows the banner above the stages. options.retrying makes it amber (it clears by itself), options.reload adds a
     * link reloading the page, options.link {text, href} a link to follow.
     */
    View.prototype.showError = function (message, options) {
        options = options || {};
        var shown = !this.errorDiv.hidden;
        clear(this.errorDiv);
        this.errorDiv.appendChild(document.createTextNode(message));
        if (options.reload) {
            this.errorDiv.appendChild(document.createTextNode(' '));
            this.errorDiv.appendChild(el('a', {href: window.location.href, class: 'dpp-error-action'}, options.reload));
        } else if (options.link) {
            this.errorDiv.appendChild(document.createTextNode(' '));
            this.errorDiv.appendChild(el('a', {href: options.link.href, class: 'dpp-error-action', target: '_blank',
                rel: 'noopener'}, options.link.text));
        }
        if (options.retrying) {
            this.errorDiv.classList.add('dpp-error-retrying');
        } else {
            this.errorDiv.classList.remove('dpp-error-retrying');
        }
        this.errorDiv.hidden = false;
        if (!shown) {
            this.redrawConnectors();  // the banner pushes the stages down under arrows drawn without it
        }
    };

    View.prototype.hideError = function () {
        var shown = !this.errorDiv.hidden;
        this.errorDiv.hidden = true;
        clear(this.errorDiv);
        if (shown) {
            this.redrawConnectors();
        }
    };

    /** Redraws the arrows after something above the stages changed height, once there are arrows to draw. */
    View.prototype.redrawConnectors = function () {
        if (this.relations && this.relations.length) {
            this.drawConnectors();
        }
    };

    /** What must be the same for the page to be left alone: everything but the parts that tick while a build runs. */
    function fingerprint(components) {
        return JSON.stringify(components, function (key, value) {
            if (key === 'progress' || key === 'duration' || key === 'totalBuildTime' || key === 'estimatedEnd') {
                return undefined;
            }
            return value;
        });
    }

    /** A poll that found the model unchanged: only the texts that tell time move on. */
    View.prototype.unchanged = function () {
        this.lastUpdate = Date.now();
        this.hideError();
        if (this.lastComponents) {
            this.updateLive(this.lastComponents);
        }
        this.countDown();
    };

    View.prototype.refresh = function (data) {
        this.lastUpdate = Date.now();
        this.hideError();
        this.settings = data.settings || this.settings;
        if (data.serverTime) {
            this.clockOffset = data.serverTime - Date.now();  // countdowns run on the server's clock
        }
        var components = data.components || [];
        this.lastComponents = components;
        var print = fingerprint(components);
        if (this.lastRendered !== print) {
            this.render(components);
            this.lastRendered = print;
        } else {
            this.updateLive(components);
        }
        this.drawConnectors();
        this.countDown();
    };

    View.prototype.render = function (components) {
        var self = this;
        var count = Math.max(1, parseInt(this.settings.noOfColumns, 10) || 1);
        clear(this.columnsDiv);
        // Set through the CSSOM rather than a style attribute in markup, so that a Content-Security-Policy
        // without 'unsafe-inline' styles is not needed.
        this.columnsDiv.style.gridTemplateColumns = 'repeat(' + count + ', minmax(max-content, 1fr))';
        this.columns = [];
        for (var i = 0; i < count; i++) {
            var column = el('div', {class: 'dpp-column'});
            this.columnsDiv.appendChild(column);
            this.columns.push(column);
        }
        this.relations = [];
        this.liveTasks = [];
        clear(this.messageDiv);
        if (this.consolidatedDiv) {
            clear(this.consolidatedDiv);
        }
        // the consolidated pipeline spans the view; the components share the columns
        var shown = components.filter(function (component) {
            if (component.consolidated && self.consolidatedDiv) {
                self.consolidatedDiv.appendChild(self.renderConsolidated(component));
                return false;
            }
            return true;
        });
        if (this.run) {
            append(this.messageDiv, ['Showing one run. ', el('a', {class: 'dpp-all-runs',
                href: this.url(this.viewUrl) + (this.fullscreen ? '?fullscreen=true' : '')}, 'Show all pipelines')]);
        } else if (shown.length === 0) {
            append(this.messageDiv, ['No pipelines configured or found. Please review the ',
                el('a', {href: this.url(this.viewUrl + 'configure')}, 'configuration'), '.']);
        }
        shown.forEach(function (component, index) {
            self.columns[index % count].appendChild(self.renderComponent(component, index));
        });
        equalizeStageHeights(this.root);
    };

    /* ------------------------------------------------------------------ the consolidated pipeline */

    function plural(count, noun) {
        return count + ' ' + noun + (count === 1 ? '' : 's');
    }

    /** One sentence on where the run of the consolidated pipeline stands; "now" is on the server's clock. */
    function consolidatedSummary(c, now, absolute) {
        var when = function (millis) {
            return absolute ? formatAbsolute(new Date(millis)) : formatRelative(new Date(millis), new Date(now));
        };
        var failed = c.failed > 0 ? ', ' + c.failed + ' failed' : '';
        var by = c.startedBy ? ' by ' + c.startedBy : '';
        var run = 'Run #' + c.number;
        switch (c.state) {
            case 'RUNNING':
                return run + ': batch ' + c.batch + ' of ' + c.batches + ' is running, ' + c.finished + ' of '
                    + plural(c.total, 'pipeline') + ' finished' + failed + '; started ' + when(c.startedAt) + by;
            case 'SLEEPING':
                var left = Math.ceil((c.nextBatchAt - now) / 1000);
                return run + ': batch ' + c.batch + ' of ' + c.batches + ' has finished, the next batch '
                    + (left > 0 ? 'starts in ' + plural(left, 'second') : 'is about to start') + '; ' + c.finished
                    + ' of ' + plural(c.total, 'pipeline') + ' finished' + failed;
            case 'STOPPING':
                return run + ': stopped' + (c.stoppedBy ? ' by ' + c.stoppedBy : '') + ', waiting for the pipelines of batch '
                    + c.batch + ' to finish; no further batch will start';
            case 'FINISHED':
                return run + ' finished ' + when(c.finishedAt) + ' after ' + formatDuration(c.finishedAt - c.startedAt)
                    + ': ' + plural(c.total, 'pipeline') + (c.failed > 0 ? ', ' + c.failed + ' failed' : ', none failed')
                    + (by ? '; started' + by : '');
            case 'STOPPED':
                return run + ' was stopped' + (c.stoppedBy ? ' by ' + c.stoppedBy : '') + ' ' + when(c.finishedAt)
                    + ' after batch ' + c.batch + ' of ' + c.batches + ': ' + c.finished + ' of '
                    + plural(c.total, 'pipeline') + ' ran' + failed;
            default:
                return c.total === 0 ? 'The view has no pipelines to run.'
                    : 'Runs the ' + plural(c.total, 'pipeline') + ' of this view, ' + c.concurrentPipelines
                    + ' at a time, and sleeps ' + plural(c.sleepSeconds, 'second') + ' between two batches.'
                    + (c.estimatedDuration ? ' A run takes about ' + roughly(c.estimatedDuration) + '.' : '');
        }
    }

    /** A length of time in words, "40 minutes" or "2 hours". */
    function roughly(millis) {
        return formatRelative(new Date(millis), new Date(0)).replace(/^in /, '');
    }

    /**
     * When the run going on is expected to end, on the viewer's clock, or nothing when no run is going or nothing
     * is known of how long its pipelines take; "now" is on the server's clock, as the expected end is.
     */
    function consolidatedEta(c, now) {
        if (!c.active || !c.estimatedEnd) {
            return '';
        }
        if (c.estimatedEnd - now < 45000) {
            return 'Expected to finish any moment now';
        }
        var end = new Date(c.estimatedEnd - (now - Date.now()));
        return 'Expected to finish around ' + pad(end.getHours()) + ':' + pad(end.getMinutes()) + ', '
            + formatRelative(new Date(c.estimatedEnd), new Date(now));
    }

    View.prototype.now = function () {
        return Date.now() + this.clockOffset;
    };

    /** While the run sleeps between two batches its countdown moves every second, and a poll follows its end. */
    View.prototype.countDown = function () {
        var self = this;
        window.clearInterval(this.countdownTimer);
        this.countdownTimer = null;
        var sleeping = null;
        (this.lastComponents || []).forEach(function (component) {
            if (component.consolidated && component.consolidated.state === 'SLEEPING') {
                sleeping = component.consolidated;
            }
        });
        if (!sleeping) {
            return;
        }
        this.countdownTimer = window.setInterval(function () {
            self.updateLive(self.lastComponents);
            // one early poll per sleep: when it is still sleeping then, the regular polls take over
            if (self.now() > sleeping.nextBatchAt + 3000 && self.polledAfter !== sleeping.nextBatchAt) {
                self.polledAfter = sleeping.nextBatchAt;
                window.clearTimeout(self.timer);
                self.poll();
            }
        }, 1000);
    };

    View.prototype.renderConsolidated = function (component) {
        var c = component.consolidated;
        var section = el('section', {class: 'pipeline-component pipeline-consolidated consolidated-' + c.state,
            'data-component': component.index});
        var heading = el('h1', {class: 'pipeline-title'}, component.name);
        if (this.settings.allowPipelineStart && c.permitted) {
            if (!c.active) {
                heading.appendChild(button('consolidated-start', 'consolidated-start', 'play',
                    'Run the ' + plural(c.total, 'pipeline') + ', ' + c.concurrentPipelines + ' at a time',
                    {'data-total': c.total, 'data-concurrent': c.concurrentPipelines}));
            } else if (c.state !== 'STOPPING') {
                heading.appendChild(button('consolidated-stop', 'consolidated-stop', 'stop',
                    'Stop the run: no further batch starts, the running pipelines go on', {}));
            } else {
                // the way out when a pipeline of the batch can never end
                heading.appendChild(button('consolidated-stop consolidated-abandon', 'consolidated-stop', 'stop',
                    'End the run now, without waiting for the running pipelines', {'data-abandon': 'true'}));
            }
        }
        section.appendChild(heading);
        var summary = el('h2', {class: 'pipeline-heading consolidated-summary'},
            consolidatedSummary(c, this.now(), this.settings.showAbsoluteDateTime));
        this.liveTasks.push({element: summary, kind: 'consolidated'});
        section.appendChild(summary);
        var eta = el('h2', {class: 'pipeline-heading consolidated-eta'}, consolidatedEta(c, this.now()));
        eta.hidden = !eta.textContent;
        this.liveTasks.push({element: eta, kind: 'eta'});
        section.appendChild(eta);
        (component.pipelines || []).forEach(function (pipeline, i) {
            section.appendChild(this.renderPipeline(component, pipeline, i));
        }, this);
        return section;
    };

    View.prototype.renderComponent = function (component, index) {
        var self = this;
        var section = el('section', {class: 'pipeline-component', 'data-component': component.index});
        section.appendChild(this.renderHeading(component, index));
        if (component.error) {
            section.appendChild(el('div', {class: 'pipeline-error', role: 'alert'}, component.error));
            return section;
        }
        section.appendChild(this.renderPagination(component));
        var pipelines = component.pipelines || [];
        if (pipelines.length === 0) {
            section.appendChild(el('p', {class: 'dpp-empty'}, 'No builds done yet.'));
        }
        pipelines.forEach(function (pipeline, i) {
            if (pipeline.aggregated) {
                if (pipelines.length > 1) {
                    section.appendChild(el('h2', {class: 'pipeline-heading'}, 'Aggregated view'));
                }
            } else {
                section.appendChild(self.renderPipelineHeading(pipeline, component));
                if (self.settings.showParameters && pipeline.parameters && pipeline.parameters.length > 0) {
                    section.appendChild(renderParameters(pipeline.parameters));
                }
                if (self.settings.showTotalBuildTime) {
                    var total = el('h3', {class: 'total-build-time'}, 'Total build time: ' + formatDuration(pipeline.totalBuildTime));
                    self.liveTasks.push({element: total, key: component.index + '|' + pipeline.id, kind: 'total'});
                    section.appendChild(total);
                }
                if (pipeline.changes && pipeline.changes.length > 0) {
                    section.appendChild(renderChangeLog(pipeline.changes));
                }
                var runTests = renderTests(self, self.settings, pipeline);
                if (runTests) {
                    section.appendChild(el('div', {class: 'pipeline-tests'}, runTests));
                }
                var analysis = renderAnalysis(self, self.settings, pipeline);
                if (analysis) {
                    section.appendChild(el('div', {class: 'pipeline-analysis'}, analysis));
                }
            }
            section.appendChild(self.renderPipeline(component, pipeline, i));
        });
        section.appendChild(this.renderPagination(component));
        return section;
    };

    /** The parameters a pipeline ran with, as name=value; a sensitive value arrives masked from the server. */
    function renderParameters(parameters) {
        var list = el('ul', {class: 'pipeline-parameters', 'aria-label': 'Parameters'});
        parameters.forEach(function (parameter) {
            list.appendChild(el('li', {class: 'pipeline-parameter'}, [
                el('span', {class: 'parameter-name'}, parameter.name), '=',
                el('span', {class: 'parameter-value' + (parameter.sensitive ? ' parameter-sensitive' : ''),
                    title: parameter.sensitive ? 'A sensitive value, not shown' : null}, parameter.value)]));
        });
        return list;
    }

    View.prototype.renderHeading = function (component, index) {
        var heading = el('h1', {class: 'pipeline-title'}, component.name);
        if (this.settings.allowPipelineStart && component.firstJob) {
            heading.appendChild(document.createTextNode(' '));
            var link;
            if (component.firstJob.parameterized) {
                link = el('a', {id: 'startpipeline-' + index, class: 'task-icon-link task-trigger-parametrized-build',
                    href: this.url(component.firstJob.url + 'build?delay=0sec'), title: 'Build with parameters'});
            } else {
                link = el('a', {id: 'startpipeline-' + index, class: 'task-icon-link task-trigger-build', href: '#',
                    'data-action': 'start', 'data-url': component.firstJob.url, 'data-name': component.firstJob.fullName,
                    title: 'Build now'});
            }
            link.appendChild(icon('clock', 'Build now'));
            heading.appendChild(link);
        }
        return heading;
    };

    View.prototype.renderPagination = function (component) {
        var paging = component.paging;
        if (this.fullscreen || !paging || paging.pages <= 1) {
            return document.createDocumentFragment();
        }
        var self = this;
        var div = el('nav', {class: 'pagination', 'aria-label': 'Older pipelines of ' + component.name});
        var current = paging.page;
        var first = Math.floor((current - 1) / PAGE_WINDOW) * PAGE_WINDOW + 1;
        var last = Math.min(paging.pages, first + PAGE_WINDOW - 1);
        function link(page, label, extraClass) {
            return el('a', {href: '?component=' + component.index + '&page=' + page, class: extraClass,
                'data-action': 'page', 'data-component': component.index, 'data-page': page}, label);
        }
        if (first > 1) {
            div.appendChild(link(first - 1, 'Prev', 'pagination-prev'));
        }
        for (var page = first; page <= last; page++) {
            if (page === current) {
                div.appendChild(el('span', {class: 'active_link'}, el('a', null, String(page))));
            } else {
                div.appendChild(link(page, String(page), null));
            }
        }
        if (last < paging.pages) {
            div.appendChild(link(last + 1, 'Next', 'pagination-next'));
        }
        div.appendChild(el('span', {class: 'pagination-total'}, paging.total + ' pipelines'));
        return div;
    };

    /** The address of the view opened on one run of a component; it keeps working when newer runs push it down. */
    View.prototype.runLink = function (component, pipeline) {
        var url = new URL(this.url(this.viewUrl), window.location.href);
        url.search = 'component=' + component.index + '&run=' + pipeline.buildNumber
            + (this.fullscreen ? '&fullscreen=true' : '');
        return url.href;
    };

    View.prototype.renderPipelineHeading = function (pipeline, component) {
        var heading = el('h2', {class: 'pipeline-heading'}, pipeline.version);
        if (component && pipeline.buildNumber && !component.consolidated) {
            heading.appendChild(document.createTextNode(' '));
            var link = el('a', {class: 'task-icon-link pipeline-link', href: this.runLink(component, pipeline),
                'data-action': 'copy-link', title: 'Copy a link to this run'});
            link.appendChild(icon('link', 'Copy a link to this run'));
            heading.appendChild(link);
        }
        var triggered = [];
        (pipeline.triggers || []).forEach(function (trigger, index) {
            triggered.push(index === 0 ? ' ' : ', ');
            triggered.push(el('span', {class: 'trigger trigger-' + cssIdentifier(trigger.type)}, trigger.description));
        });
        if (pipeline.contributors && pipeline.contributors.length > 0) {
            triggered.push(' changes by ' + pipeline.contributors.map(function (contributor) {
                return contributor.name;
            }).join(', '));
        }
        if (triggered.length > 0) {
            heading.appendChild(document.createTextNode(' triggered by'));
            append(heading, triggered);
        }
        var started = el('span', {class: 'pipeline-started'}, formatDate(pipeline.timestamp, this.settings.showAbsoluteDateTime));
        this.liveTasks.push({element: started, timestamp: pipeline.timestamp, kind: 'time'});
        append(heading, [' started ', started]);
        var shown = 0;
        (pipeline.stages || []).forEach(function (stage) {
            shown = Math.max(shown, badness(stage.status), worstBadness(stage.tasks));
        });
        if (badness(pipeline.status) > shown) {
            heading.appendChild(document.createTextNode(' '));
            heading.appendChild(el('span', {class: 'pipeline-status ' + pipeline.status.type,
                title: 'The run ' + OUTCOME[pipeline.status.type][0] + ' outside its stages'}, OUTCOME[pipeline.status.type][1]));
        }
        var permissions = pipeline.permissions || {};
        if (this.settings.allowRebuild && pipeline.rebuildable && permissions.build && pipeline.buildNumber && pipeline.jobFullName) {
            heading.appendChild(document.createTextNode(' '));
            heading.appendChild(button('pipeline-rebuild', 'rebuild', 'rebuild', 'Run the pipeline again', {
                'data-project': pipeline.jobFullName, 'data-build': pipeline.buildNumber}));
        }
        return heading;
    };

    View.prototype.renderPipeline = function (component, pipeline, instanceIndex) {
        var self = this;
        var section = el('section', {class: 'pipeline' + (pipeline.aggregated ? ' pipeline-aggregated' : ''),
            'data-pipeline': pipeline.id});
        var row = el('div', {class: 'pipeline-row'});
        section.appendChild(row);
        var rowIndex = 0;
        var column = 0;
        var elements = {};
        var open = null;
        (pipeline.stages || []).forEach(function (stage) {
            if (stage.subPipeline && self.openSubPipeline === subPipelineKey(component, pipeline, stage)) {
                open = stage;
            }
            while (stage.row > rowIndex) {
                row = el('div', {class: 'pipeline-row'});
                section.appendChild(row);
                column = 0;
                rowIndex++;
            }
            while (stage.column > column) {
                row.appendChild(el('div', {class: 'pipeline-cell'}, el('div', {class: 'stage hide', 'aria-hidden': 'true'})));
                column++;
            }
            var stageDiv = self.renderStage(component, pipeline, stage, instanceIndex);
            elements[stage.id] = stageDiv;
            row.appendChild(el('div', {class: 'pipeline-cell'}, stageDiv));
            column++;
        });
        (pipeline.stages || []).forEach(function (stage) {
            (stage.downstream || []).forEach(function (target) {
                if (elements[stage.id] && elements[target]) {
                    self.relations.push({source: elements[stage.id], target: elements[target]});
                }
            });
        });
        if (open) {
            section.appendChild(this.renderSubPipeline(component, pipeline, open, instanceIndex));
        }
        return section;
    };

    function subPipelineKey(component, pipeline, stage) {
        return component.index + '|' + pipeline.id + '|' + stage.id;
    }

    /** The rows of a sub-pipeline of started builds, as a pipeline of its own for the keys of its tasks. */
    function subPipelineRows(pipeline, stage) {
        return {id: pipeline.id + '/' + stage.id, aggregated: false};
    }

    /** The lanes of a stage's sub-pipeline, one dot each. */
    function renderLanes(sub) {
        var lanes = el('div', {class: 'stage-lanes', 'aria-hidden': 'true'});
        (sub.lanes || []).forEach(function (lane) {
            var type = lane && lane.type || 'IDLE';
            lanes.appendChild(el('span', {class: 'lane-dot', 'data-status': type, title: OUTCOME[type] ? OUTCOME[type][1]
                : type.charAt(0) + type.slice(1).toLowerCase().replace(/_/g, ' ')}));
        });
        return lanes;
    }

    /**
     * The open sub-pipeline of a stage, under the run's stages at full width: the pipeline its build names, drawn
     * as a component draws it, or the builds it started, one row each.
     */
    View.prototype.renderSubPipeline = function (component, pipeline, stage, instanceIndex) {
        var self = this;
        var sub = stage.subPipeline;
        var panel = el('section', {class: 'sub-pipeline', 'data-sub-pipeline': stage.id,
            'aria-label': 'Sub-pipeline of ' + stage.name}, el('h3', {class: 'sub-pipeline-title'}, [
            el('span', {class: 'sub-pipeline-stage'}, stage.name), ' \u00b7 ',
            el('a', {href: this.url(sub.url)}, sub.build)]));
        if (sub.pipeline) {
            panel.appendChild(this.renderPipeline(component, sub.pipeline, instanceIndex));
        } else {
            var rows = subPipelineRows(pipeline, stage);
            (sub.rows || []).forEach(function (row) {
                append(panel, el('div', {class: 'sub-pipeline-row'}, self.renderTask(component, rows, row, instanceIndex)));
            });
        }
        return panel;
    };

    View.prototype.toggleSubPipeline = function (key) {
        this.openSubPipeline = this.openSubPipeline === key ? null : key;
        if (this.lastComponents) {
            this.render(this.lastComponents);
            this.drawConnectors();
        }
    };

    View.prototype.renderStage = function (component, pipeline, stage, instanceIndex) {
        var self = this;
        var header = el('div', {class: 'stage-header'}, el('div', {class: 'stage-name'}, stage.name));
        if (badness(stage.status) > worstBadness(stage.tasks)) {
            header.classList.add(stage.status.type);
            header.title = 'The stage ' + OUTCOME[stage.status.type][0] + ' in steps outside its tasks';
        }
        if (pipeline.aggregated) {
            header.appendChild(el('div', {class: 'stage-version'}, stage.version || 'N/A'));
        }
        var stageDiv = el('div', {class: 'stage ' + 'stage_' + cssIdentifier(stage.name), 'data-stage': stage.id}, header);
        (stage.tasks || []).forEach(function (task) {
            append(stageDiv, self.renderTask(component, pipeline, task, instanceIndex));
        });
        if (stage.subPipeline) {
            var key = subPipelineKey(component, pipeline, stage);
            var open = this.openSubPipeline === key;
            stageDiv.classList.add('stage-has-sub');
            if (open) {
                stageDiv.classList.add('stage-open');
            }
            stageDiv.setAttribute('data-action', 'sub-pipeline');
            stageDiv.setAttribute('data-key', key);
            stageDiv.setAttribute('role', 'button');
            stageDiv.setAttribute('tabindex', '0');
            stageDiv.setAttribute('aria-expanded', String(open));
            stageDiv.title = (open ? 'Close' : 'Open') + ' the sub-pipeline of ' + stage.subPipeline.build;
            stageDiv.appendChild(renderLanes(stage.subPipeline));
        }
        return stageDiv;
    };

    View.prototype.renderTask = function (component, pipeline, task, instanceIndex) {
        var settings = this.settings;
        var status = task.status || {type: 'IDLE'};
        var active = status.type === 'RUNNING' || status.type === 'PAUSED_PENDING_INPUT';
        var permissions = task.permissions || {};
        var header = el('div', {class: 'task-header'},
            el('div', {class: 'taskname'}, el('a', {href: this.url(task.url)}, task.name)));
        var actions = el('div', {class: 'task-actions'});
        // a task of the consolidated pipeline is a whole pipeline, which is acted on in its own component
        if (!pipeline.aggregated && !component.consolidated) {
            if (settings.allowManualTriggers && task.manual && task.manual.enabled && permissions.build) {
                actions.appendChild(button('task-manual', 'manual', 'play', 'Trigger manual build', {
                    'data-project': task.jobFullName, 'data-upstream': task.manual.upstreamJob, 'data-build': task.manual.upstreamBuild}));
            }
            if (task.requiresInput && permissions.build) {
                if (task.inputUrl) {
                    // the input step has parameters, which only its own page can collect
                    actions.appendChild(el('a', {class: 'dpp-button task-manual-specify task-input-link',
                        href: this.url(task.inputUrl), title: 'Provide input', 'aria-label': 'Provide input'},
                        icon('input', 'Provide input')));
                } else {
                    actions.appendChild(button('task-manual-specify', 'input', 'input', 'Proceed input step', {
                        'data-project': task.jobFullName, 'data-build': task.buildNumber, 'data-task': task.id}));
                }
            }
            if (settings.allowRebuild && task.rebuildable && permissions.build && task.buildNumber) {
                actions.appendChild(button('task-rebuild', 'rebuild', 'rebuild',
                    task.restart ? 'Restart from stage ' + task.restart : 'Rebuild', {
                        'data-project': task.jobFullName, 'data-build': task.buildNumber, 'data-stage': task.restart}));
            }
            if (settings.allowAbort && active && permissions.cancel && task.buildNumber) {
                actions.appendChild(button('task-abort', 'abort', 'stop', 'Abort build', {
                    'data-project': task.jobFullName, 'data-build': task.buildNumber}));
            }
        }
        if (actions.childNodes.length > 0) {
            header.appendChild(actions);
        }
        var details = el('div', {class: 'task-details'});
        var timestamp = el('div', {class: 'timestamp'}, formatDate(status.timestamp, settings.showAbsoluteDateTime));
        var duration = el('div', {class: 'duration'}, shownDuration(status));
        append(details, [timestamp, duration]);
        // a queued build says what it waits for, as the queue puts it; its duration is how long it has waited
        var why = status.type === 'QUEUED' && status.why ? el('div', {class: 'task-why', title: status.why}, status.why) : null;
        var progress = el('div', {class: 'task-progress ' + (active ? 'task-progress-running' : 'task-progress-notrunning')},
            el('div', {class: 'task-content'}, [header, details, why]));
        progress.style.width = (active && status.progress !== null && status.progress !== undefined ? status.progress : 100) + '%';
        var classes = 'stage-task ' + status.type + (task.manual ? ' manual' : '');
        var taskDiv = el('div', {class: classes, 'data-task': task.id}, progress);
        this.liveTasks.push({element: taskDiv, timestamp: timestamp, duration: duration, progress: progress,
            key: component.index + '|' + pipeline.id + '|' + task.id, kind: 'task'});
        return [taskDiv, renderDescription(settings, task), renderTests(this, settings, task),
            renderAnalysis(this, settings, task), renderPromotions(this, settings, task)];
    };

    /** How long a build took, has been running, or has waited in the queue; nothing for one that has not happened. */
    function shownDuration(status) {
        var going = status.type === 'RUNNING' || status.type === 'PAUSED_PENDING_INPUT' || status.type === 'QUEUED';
        return status.timestamp && (going || status.duration > 0) ? formatDuration(status.duration) : '';
    }

    function button(className, action, iconName, label, data) {
        var attributes = {type: 'button', class: 'dpp-button ' + className, 'data-action': action, title: label,
            'aria-label': label};
        Object.keys(data).forEach(function (name) {
            attributes[name] = data[name];
        });
        return el('button', attributes, icon(iconName, label));
    }

    /** Only the relative times, elapsed times and progress bars change when the pipelines themselves did not. */
    View.prototype.updateLive = function (components) {
        var byKey = {};
        var pipelinesByKey = {};
        var consolidated = null;
        components.forEach(function (component) {
            consolidated = component.consolidated || consolidated;
            (component.pipelines || []).forEach(function (pipeline) {
                pipelinesByKey[component.index + '|' + pipeline.id] = pipeline;
                (pipeline.stages || []).forEach(function (stage) {
                    (stage.tasks || []).forEach(function (task) {
                        byKey[component.index + '|' + pipeline.id + '|' + task.id] = task;
                    });
                    var sub = stage.subPipeline;
                    if (sub) {
                        var rows = subPipelineRows(pipeline, stage);
                        (sub.rows || []).forEach(function (task) {
                            byKey[component.index + '|' + rows.id + '|' + task.id] = task;
                        });
                        ((sub.pipeline && sub.pipeline.stages) || []).forEach(function (inner) {
                            (inner.tasks || []).forEach(function (task) {
                                byKey[component.index + '|' + sub.pipeline.id + '|' + task.id] = task;
                            });
                        });
                    }
                });
            });
        });
        var settings = this.settings;
        var now = this.now();
        this.liveTasks.forEach(function (live) {
            if (live.kind === 'time') {
                live.element.textContent = formatDate(live.timestamp, settings.showAbsoluteDateTime);
                return;
            }
            if (live.kind === 'consolidated') {
                if (consolidated) {
                    live.element.textContent = consolidatedSummary(consolidated, now, settings.showAbsoluteDateTime);
                }
                return;
            }
            if (live.kind === 'eta') {
                if (consolidated) {
                    live.element.textContent = consolidatedEta(consolidated, now);
                    live.element.hidden = !live.element.textContent;
                }
                return;
            }
            if (live.kind === 'total') {
                var pipeline = pipelinesByKey[live.key];
                if (pipeline) {
                    live.element.textContent = 'Total build time: ' + formatDuration(pipeline.totalBuildTime);
                }
                return;
            }
            var task = byKey[live.key];
            if (!task || !task.status) {
                return;
            }
            var status = task.status;
            var active = status.type === 'RUNNING' || status.type === 'PAUSED_PENDING_INPUT';
            live.timestamp.textContent = formatDate(status.timestamp, settings.showAbsoluteDateTime);
            live.duration.textContent = shownDuration(status);
            if (active && status.progress !== null && status.progress !== undefined) {
                live.progress.style.width = status.progress + '%';
            }
        });
    };

    /* ------------------------------------------------------------------ info panels */

    function panel(children) {
        return el('div', {class: 'infoPanelOuter'}, el('div', {class: 'infoPanel'}, el('div', {class: 'infoPanelInner'}, children)));
    }

    function renderDescription(settings, task) {
        if (!settings.showDescription || !task.description) {
            return null;
        }
        var inner = el('div', {class: 'infoPanelInner task-description'});
        // Already formatted by the server with the Jenkins markup formatter, like a job description.
        inner.innerHTML = task.description;
        return el('div', {class: 'infoPanelOuter'}, el('div', {class: 'infoPanel'}, inner));
    }

    /** The test counts of a task, or of a Pipeline run for what was recorded outside its tasks. */
    function renderTests(view, settings, owner) {
        if (!settings.showTestResults || !owner.tests || owner.tests.length === 0) {
            return null;
        }
        return owner.tests.map(function (tests) {
            return panel([
                el('a', {href: view.url(tests.url)}, tests.name),
                el('table', {class: 'dpp-table test-results'}, [
                    el('thead', null, el('tr', null, [el('th', null, 'Total'), el('th', null, 'Failed'), el('th', null, 'Skipped')])),
                    el('tbody', null, el('tr', null, [el('td', null, tests.total), el('td', {class: tests.failed > 0 ? 'failed' : null}, tests.failed), el('td', null, tests.skipped)]))
                ])
            ]);
        });
    }

    /** The warning counts of a task, or of a whole Pipeline run when they belong to the run. */
    function renderAnalysis(view, settings, owner) {
        if (!settings.showStaticAnalysisResults || !owner.analysis || owner.analysis.length === 0) {
            return null;
        }
        var body = el('tbody');
        owner.analysis.forEach(function (analysis) {
            body.appendChild(el('tr', null, [
                el('td', null, el('a', {href: view.url(analysis.url)}, analysis.name)),
                el('td', {class: 'analysis-count'}, analysis.high),
                el('td', {class: 'analysis-count'}, analysis.normal),
                el('td', {class: 'analysis-count'}, analysis.low)
            ]));
        });
        return panel(el('table', {class: 'dpp-table analysis-results'}, [
            el('thead', null, el('tr', null, [el('th', null, 'Warnings'), el('th', {class: 'analysis-header'}, 'High'),
                el('th', {class: 'analysis-header'}, 'Normal'), el('th', {class: 'analysis-header'}, 'Low')])),
            body
        ]));
    }

    function renderPromotions(view, settings, task) {
        if (!settings.showPromotions || !task.promotions || task.promotions.length === 0) {
            return null;
        }
        return task.promotions.map(function (promotion) {
            var layer = el('div', {class: 'promo-layer'}, [
                el('img', {class: 'promo-icon', height: '16', width: '16', alt: '', src: view.rootUrl + promotion.icon}),
                el('span', {class: 'promo-name'}, el('a', {href: view.url(task.url) + 'promotion'}, promotion.name)),
                promotion.user && promotion.user !== 'anonymous' ? el('span', {class: 'promo-user'}, promotion.user) : null,
                el('span', {class: 'promo-time'}, formatDuration(promotion.duration))
            ]);
            (promotion.params || []).forEach(function (param) {
                layer.appendChild(el('div', {class: 'promo-param'}, multiline(param)));
            });
            return panel(layer);
        });
    }

    function renderChangeLog(changes) {
        var div = el('div', {class: 'changes'}, el('h3', null, 'Changes'));
        changes.forEach(function (change) {
            var commit = el('span', {class: 'change-commit-id'}, change.commitId);
            div.appendChild(el('div', {class: 'change'}, [
                el('div', {class: 'change-author'}, change.author ? change.author.name : ''),
                el('div', {class: 'change-commit'}, change.url ? el('a', {href: change.url}, commit) : commit),
                el('div', {class: 'change-message'}, multiline(change.message))
            ]));
        });
        return div;
    }

    /* ------------------------------------------------------------------ layout */

    /** Gives every stage box in a row the height of the tallest one; placeholders keep their natural height. */
    function equalizeStageHeights(root) {
        Array.prototype.forEach.call(root.querySelectorAll('.pipeline-row'), function (row) {
            var stages = Array.prototype.filter.call(row.querySelectorAll('.pipeline-cell > .stage'), function (stage) {
                return !stage.classList.contains('hide');
            });
            stages.forEach(function (stage) {
                stage.style.height = 'auto';
            });
            var max = stages.reduce(function (height, stage) {
                return Math.max(height, stage.offsetHeight);
            }, 0);
            if (max > 0) {
                stages.forEach(function (stage) {
                    stage.style.height = max + 'px';
                });
            }
        });
    }

    View.prototype.connectorLayer = function () {
        var svg = this.root.querySelector('svg.pipeline-connectors');
        if (svg) {
            return svg;
        }
        svg = svgEl('svg', {class: 'pipeline-connectors', 'aria-hidden': 'true'});
        var marker = svgEl('marker', {id: 'dpp-arrow-' + this.index, viewBox: '0 0 12 12', refX: '12', refY: '6',
            markerWidth: '12', markerHeight: '12', markerUnits: 'userSpaceOnUse', orient: 'auto'});
        marker.appendChild(svgEl('path', {d: 'M0,0 L12,6 L0,12 L1.2,6 z'}));
        var defs = svgEl('defs');
        defs.appendChild(marker);
        svg.appendChild(defs);
        this.root.appendChild(svg);
        return svg;
    };

    /** Draws one orthogonal arrow per stage relation on an SVG overlay covering the view. */
    View.prototype.drawConnectors = function () {
        var root = this.root;
        var svg = this.connectorLayer();
        Array.prototype.slice.call(svg.querySelectorAll('path.relation')).forEach(function (path) {
            svg.removeChild(path);
        });
        svg.setAttribute('width', '0');
        svg.setAttribute('height', '0');
        svg.setAttribute('width', String(root.scrollWidth));
        svg.setAttribute('height', String(root.scrollHeight));
        var rootRect = root.getBoundingClientRect();
        var originX = rootRect.left + root.clientLeft - root.scrollLeft;
        var originY = rootRect.top + root.clientTop - root.scrollTop;
        var markerRef = 'url(#dpp-arrow-' + this.index + ')';
        this.relations.forEach(function (relation) {
            var sourceRect = relation.source.getBoundingClientRect();
            var targetRect = relation.target.getBoundingClientRect();
            var sx = sourceRect.right - originX;
            var sy = sourceRect.top + CONNECTOR_ANCHOR_OFFSET - originY;
            var tx = targetRect.left - originX - CONNECTOR_GAP;
            var ty = targetRect.top + CONNECTOR_ANCHOR_OFFSET - originY;
            var d;
            if (Math.abs(sy - ty) < 1) {
                d = 'M' + sx + ',' + sy + ' L' + tx + ',' + ty;
            } else if (tx <= sx && targetRect.top >= sourceRect.bottom) {
                // on to the next row of a pipeline that wraps: out to the right, back between the rows, in from the left
                var out = sx + CONNECTOR_STUB;
                var back = Math.max(1, tx - CONNECTOR_STUB);
                var between = (sourceRect.bottom + targetRect.top) / 2 - originY;
                d = 'M' + sx + ',' + sy + ' L' + out + ',' + sy + ' L' + out + ',' + between + ' L' + back + ',' + between
                    + ' L' + back + ',' + ty + ' L' + tx + ',' + ty;
            } else {
                var elbow = Math.max(sx + CONNECTOR_STUB, tx - CONNECTOR_STUB);
                d = 'M' + sx + ',' + sy + ' L' + elbow + ',' + sy + ' L' + elbow + ',' + ty + ' L' + tx + ',' + ty;
            }
            svg.appendChild(svgEl('path', {class: 'relation', d: d, 'marker-end': markerRef}));
        });
    };

    /* ------------------------------------------------------------------ actions */

    View.prototype.post = function (relativeUrl, params, description) {
        var self = this;
        var headers = {'Content-Type': 'application/x-www-form-urlencoded'};
        if (this.crumbField && this.crumbValue) {
            headers[this.crumbField] = this.crumbValue;
        }
        return fetch(this.url(relativeUrl), {method: 'POST', credentials: 'same-origin', headers: headers,
            body: encodeForm(params)}).then(function (response) {
            if (!response.ok) {
                return response.text().then(function (text) {
                    var reason = (text || '').replace(/<[^>]*>/g, ' ').replace(/\s+/g, ' ').trim();
                    throw new Error(response.status + (reason ? ': ' + reason.substring(0, 300) : ''));
                });
            }
            window.clearTimeout(self.timer);
            self.timer = window.setTimeout(function () {
                self.poll();
            }, 500);
        }).catch(function (error) {
            self.showError('Could not ' + description + ': ' + (error && error.message ? error.message : error));
        });
    };

    /* ------------------------------------------------------------------ the manual step's parameter form */

    /**
     * Starts a manual step. When its job has parameters the step can take, a form opens first, prefilled from the
     * upstream build and the job's defaults; otherwise the step starts at once with those values.
     */
    View.prototype.manualStep = function (button, step) {
        var self = this;
        var description = 'trigger ' + step.project;
        fetch(this.url(this.viewUrl + 'manualStepParameters?' + encodeForm(step)),
            {credentials: 'same-origin', cache: 'no-store', headers: {Accept: 'application/json'}}).then(function (response) {
            if (!response.ok) {
                throw new Error(response.status + ' ' + response.statusText);
            }
            return response.json();
        }).then(function (answer) {
            var form = answer || {};
            if (form.editable && form.parameters && form.parameters.length > 0) {
                self.showParameterForm(button, step, form.parameters);
            } else {
                self.post(self.viewUrl + 'manualStep', step, description);
            }
        }).catch(function (error) {
            button.disabled = false;
            self.showError('Could not ' + description + ': ' + (error && error.message ? error.message : error));
        });
    };

    function parameterInput(parameter, id) {
        var name = 'value.' + parameter.name;
        var input;
        switch (parameter.type) {
            case 'boolean':
                input = el('input', {type: 'checkbox', id: id, name: name, checked: parameter.value === 'true'});
                break;
            case 'choice':
                input = el('select', {id: id, name: name});
                (parameter.choices || []).forEach(function (choice) {
                    input.appendChild(el('option', {value: choice, selected: choice === parameter.value}, choice));
                });
                break;
            case 'text':
                input = el('textarea', {id: id, name: name, rows: 3});
                input.value = parameter.value;
                break;
            case 'password':
                input = el('input', {type: 'password', id: id, name: name, autocomplete: 'off',
                    placeholder: 'Leave empty to keep the current value'});
                break;
            case 'string':
                input = el('input', {type: 'text', id: id, name: name});
                input.value = parameter.value;
                break;
            default:
                return el('span', {class: 'parameter-fixed', id: id}, 'Passed on as without the form');
        }
        return input;
    }

    View.prototype.showParameterForm = function (button, step, parameters) {
        var self = this;
        this.closeParameterForm();
        var form = el('form', {class: 'dpp-parameters-form', 'aria-label': 'Parameters for ' + step.project});
        form.appendChild(el('h2', null, 'Build ' + step.project + ' with parameters'));
        parameters.forEach(function (parameter, index) {
            var id = 'dpp-parameter-' + self.index + '-' + index;
            var row = el('div', {class: 'dpp-parameter-field'}, el('label', {for: id}, parameter.name));
            row.appendChild(parameterInput(parameter, id));
            if (parameter.description) {
                row.appendChild(el('div', {class: 'dpp-parameter-description'}, parameter.description));
            }
            form.appendChild(row);
        });
        var cancel = el('button', {type: 'button', class: 'dpp-parameters-cancel'}, 'Cancel');
        form.appendChild(el('div', {class: 'dpp-parameters-buttons'},
            [el('button', {type: 'submit', class: 'dpp-parameters-submit'}, 'Build'), ' ', cancel]));
        cancel.addEventListener('click', function () {
            self.closeParameterForm();
            button.disabled = false;
        });
        form.addEventListener('submit', function (event) {
            event.preventDefault();
            var params = {project: step.project, upstream: step.upstream, buildId: step.buildId};
            Array.prototype.forEach.call(form.querySelectorAll('[name]'), function (field) {
                params[field.name] = field.type === 'checkbox' ? String(field.checked) : field.value;
            });
            self.closeParameterForm();
            self.post(self.viewUrl + 'manualStep', params, 'trigger ' + step.project);
        });
        this.parameterForm = form;
        this.root.insertBefore(form, this.errorDiv.nextSibling);
        var first = form.querySelector('input, select, textarea');
        if (first) {
            first.focus();
        }
    };

    View.prototype.closeParameterForm = function () {
        if (this.parameterForm && this.parameterForm.parentNode) {
            this.parameterForm.parentNode.removeChild(this.parameterForm);
        }
        this.parameterForm = null;
    };

    View.prototype.onClick = function (event) {
        var target = event.target.closest ? event.target.closest('[data-action]') : null;
        if (!target || !this.root.contains(target)) {
            return;
        }
        var d = target.dataset;
        var viewUrl = this.viewUrl;
        if (d.action === 'sub-pipeline') {
            // a link or button inside the stage does its own thing
            var inner = event.target.closest('a, button');
            if (!inner || !target.contains(inner)) {
                this.toggleSubPipeline(d.key);
            }
            return;
        }
        switch (d.action) {
            case 'start':
                event.preventDefault();
                this.post(d.url + 'build?delay=0sec', {}, 'start ' + d.name);
                break;
            case 'manual':
                target.disabled = true;
                this.manualStep(target, {project: d.project, upstream: d.upstream, buildId: d.build});
                break;
            case 'rebuild':
                target.disabled = true;
                this.post(viewUrl + 'rebuild', {project: d.project, buildId: d.build, stage: d.stage || ''},
                    d.stage ? 'restart ' + d.project + ' from stage ' + d.stage : 'rebuild ' + d.project);
                break;
            case 'input':
                target.disabled = true;
                this.post(viewUrl + 'proceedInput', {project: d.project, buildId: d.build, task: d.task || ''},
                    'proceed the input step of ' + d.project);
                break;
            case 'abort':
                target.disabled = true;
                this.post(viewUrl + 'abort', {project: d.project, buildId: d.build}, 'abort ' + d.project);
                break;
            case 'consolidated-start':
                if (window.confirm('Run all ' + d.total + ' pipelines of this view, ' + d.concurrent + ' at a time?')) {
                    target.disabled = true;
                    this.post(viewUrl + 'startConsolidated', {}, 'start the consolidated pipeline');
                }
                break;
            case 'consolidated-stop':
                if (window.confirm(d.abandon ? 'End the run now? The pipelines that are running go on, but the run no longer waits for them.'
                        : 'Stop the run? No further batch will start; the pipelines that are running go on.')) {
                    target.disabled = true;
                    this.post(viewUrl + 'stopConsolidated', {}, 'stop the consolidated pipeline');
                }
                break;
            case 'copy-link':
                // with no clipboard (an insecure origin), following the link opens the run instead
                if (navigator.clipboard && navigator.clipboard.writeText) {
                    event.preventDefault();
                    navigator.clipboard.writeText(target.href).then(function () {
                        target.classList.add('copied');
                        target.title = 'Link copied';
                        window.setTimeout(function () {
                            target.classList.remove('copied');
                            target.title = 'Copy a link to this run';
                        }, 2000);
                    }, function () {
                        window.location.href = target.href;
                    });
                }
                break;
            case 'page':
                event.preventDefault();
                this.page = parseInt(d.page, 10) || 1;
                this.component = parseInt(d.component, 10) || 1;
                if (window.history && window.history.replaceState) {
                    window.history.replaceState(null, '', '?component=' + this.component + '&page=' + this.page);
                }
                window.clearTimeout(this.timer);
                this.poll();
                break;
            default:
                break;
        }
    };

    /* ------------------------------------------------------------------ start */

    function startViews() {
        Array.prototype.forEach.call(document.querySelectorAll('.dpp-view'), function (root) {
            if (!root.dppStarted) {
                root.dppStarted = true;
                new View(root).start();
            }
        });
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', startViews);
    } else {
        startViews();
    }

    window.DeliveryPipeline = {formatDate: formatDate, formatDuration: formatDuration, formatRelative: formatRelative,
        cssIdentifier: cssIdentifier};
})();
