solrAdminApp.controller('DataimportController', function($scope, $http, $routeParams, $timeout, $filter, $sce, Constants) {
  $scope.resetMenu('dataimport', Constants.IS_CORE_PAGE);

  // The second name is the one that solrconfig.xml files from Solr 8 use.
  var HANDLER_CLASSES = ['io.solrdih.plugin.DihRequestHandler',
    'org.apache.solr.handler.dataimport.DataImportHandler'];
  // How the status box looks for each outcome.
  var LOOKS = {running: 'indexing', completed: 'success', cancelled: 'aborted', failed: 'failure', interrupted: 'failure'};
  var AUTO_REFRESH = 'dataimport.autoRefresh';
  var core = encodeURIComponent($routeParams.core);
  var timer = null;
  var left = false;

  $scope.core = $routeParams.core;
  $scope.handlers = [];
  $scope.open = {config: true};
  $scope.auto = {on: localStorage.getItem(AUTO_REFRESH) !== 'off'};
  // As in Solr 8, Clean starts unchecked on this screen.
  $scope.form = {command: 'full-import', entity: '', clean: false, commit: true, optimize: false,
    debug: false, start: '', rows: '', custom: ''};

  function message(response) {
    var data = response.data;
    if (typeof data === 'string') {
      try { data = JSON.parse(data); } catch (e) { data = null; }
    }
    return (data && data.error && data.error.msg) || 'Solr did not answer (HTTP ' + response.status + ').';
  }
  function fail(response) { $scope.problem = message(response); }

  function highlighted(text, language) {
    return $sce.trustAsHtml($filter('highlight')(text, language));
  }

  // Solr writes these times in UTC, without saying so.
  function time(text) { return text ? new Date(text.replace(' ', 'T') + 'Z') : null; }

  function show(data) {
    var m = data.statusMessages || {};
    var run = data.run || {};
    $scope.state = data;
    $scope.busy = data.status === 'busy';
    $scope.updated = new Date();
    $scope.raw = highlighted(JSON.stringify(data, null, 2), 'json');
    $scope.outcome = run.outcome || 'none';
    $scope.look = LOOKS[$scope.outcome] || 'idle';

    var elapsed = (m['Time Elapsed'] || m['Time taken'] || '0:0:0').split(':');
    var seconds = elapsed[0] * 3600 + elapsed[1] * 60 + Number(elapsed[2]);
    var took = seconds < 1 ? Math.round(seconds * 1000) + 'ms' : seconds < 60 ? seconds.toFixed(1) + 's' : $filter('readableSeconds')(seconds);
    $scope.took = m['Time taken'] ? took : null;
    $scope.headline = $scope.busy ? 'Indexing since ' + took
      : $scope.outcome === 'interrupted' ? 'Solr stopped before the last import finished.'
      : m[''] || 'No import since this core started';
    $scope.started = time(m['Full Dump Started'] || m['Delta Dump started'] || run.started);
    $scope.counts = [
      ['Requests', 'Total Requests made to DataSource'],
      ['Fetched', 'Total Rows Fetched', true],
      ['Skipped', 'Total Documents Skipped'],
      ['Failed', 'Total Documents Failed'],
      ['Processed', 'Total Documents Processed', true]
    ].filter(function(c) { return m[c[1]] !== undefined; }).map(function(c) {
      return {label: c[0], title: c[1], value: Number(m[c[1]]),
        speed: c[2] && seconds >= 1 ? Math.round(m[c[1]] / seconds) : null};
    });
  }

  // POST keeps an import from being started by a link in another page.
  function send(params) {
    $timeout.cancel(timer);
    $scope.problem = null;
    $scope.sending = true;
    params.wt = 'json';
    return $http({
      method: 'POST',
      url: core + $scope.handler,
      data: Object.keys(params).map(function(k) {
        return encodeURIComponent(k) + '=' + encodeURIComponent(params[k]);
      }).join('&'),
      headers: {'Content-Type': 'application/x-www-form-urlencoded'}
    }).then(function(r) {
      if (r.data.importResponse) { $scope.problem = r.data.importResponse; }
      if (r.data.mode === 'debug') {
        // Its counts are those of the preview, so they do not belong in the status box.
        $scope.preview = highlighted(JSON.stringify(r.data, null, 2), 'json');
        $scope.open.preview = true;
        if (r.data.run && r.data.run.error) { $scope.problem = r.data.run.error; }
      } else {
        show(r.data);
      }
    }, fail).finally(function() {
      $scope.sending = false;
      poll();
    });
  }

  // Polls while a run is active, and slowly otherwise so a run started by Jenkins appears.
  function poll() {
    $timeout.cancel(timer);
    if (left || !$scope.auto.on) { return; }
    timer = $timeout(function() {
      $http.get(core + $scope.handler, {params: {command: 'status', wt: 'json'}})
        .then(function(r) { show(r.data); }, fail)
        .finally(poll);
    }, $scope.busy ? 1000 : 5000);
  }

  function loadConfig() {
    $http.get(core + $scope.handler, {
      params: {command: 'show-config'},
      transformResponse: function(text) { return text; }
    }).then(function(r) {
      $scope.config = highlighted(r.data, 'xml');
      $scope.configProblem = null;
    }, function(r) {
      $scope.config = null;
      $scope.configProblem = message(r);
    });
  }

  $scope.refresh = function() { return send({command: 'status'}); };
  // Aborts only the run on the screen, never one that started after it.
  $scope.abort = function() { send({command: 'abort', run: $scope.state.run.id}); };
  $scope.reload = function() { send({command: 'reload-config'}).then(loadConfig); };
  $scope.changeAuto = function() {
    localStorage.setItem(AUTO_REFRESH, $scope.auto.on ? 'on' : 'off');
    $scope.refresh();
  };

  function parameters() {
    var f = $scope.form;
    var params = {command: f.command, clean: f.clean};
    if (f.debug) {
      params.debug = true;
    } else {
      params.commit = f.commit;
      params.optimize = f.optimize;
    }
    ['entity', 'start', 'rows'].forEach(function(k) { if (f[k]) { params[k] = f[k]; } });
    f.custom.split('&').forEach(function(pair) {
      var at = pair.indexOf('=');
      if (at > 0) { params[pair.slice(0, at).trim()] = pair.slice(at + 1); }
    });
    return params;
  }

  $scope.submit = function() {
    var params = parameters();
    // Custom Parameters can ask for a clean import too.
    if (String(params.clean) !== 'false' && params.debug !== true) {
      $scope.pending = params;
    } else {
      $scope.execute(params);
    }
  };
  $scope.cancel = function() { $scope.pending = null; };
  $scope.execute = function(params) {
    $scope.pending = null;
    send(params);
  };
  // The question is about the form as it was.
  $scope.$watch('form', $scope.cancel, true);

  $scope.$on('$destroy', function() {
    left = true;
    $timeout.cancel(timer);
  });

  // Asks this core for the handlers in its own solrconfig.xml.
  $http.get(core + '/config/requestHandler', {params: {wt: 'json'}}).then(function(r) {
    var all = r.data.config.requestHandler;
    $scope.loaded = true;
    $scope.handlers = Object.keys(all).filter(function(name) {
      return HANDLER_CLASSES.indexOf(all[name]['class']) >= 0;
    }).sort();
    if (!$scope.handlers.length) { return; }

    // The address names the handler, so that each one can be linked to and survives a reload.
    var asked = $scope.handlers.indexOf($routeParams.handler);
    $scope.handler = $scope.handlers[Math.max(asked, 0)];
    var defaults = all[$scope.handler].defaults || {};
    var fixed = all[$scope.handler].invariants || {};
    var clean = fixed.clean === undefined ? defaults.clean : fixed.clean;
    $scope.file = fixed.config || defaults.config;
    $scope.fixedClean = fixed.clean === undefined ? null : String(fixed.clean) === 'true';
    $scope.form.clean = $scope.fixedClean === true;
    $scope.cleanHelp = 'Deletes the old documents first. This box decides for imports started here. A full import' +
      ' started by a request without a clean setting ' +
      (clean === undefined || String(clean) === 'true' ? 'deletes them.' : 'keeps them.');
    $scope.refresh();
    loadConfig();
  }, fail);
});
