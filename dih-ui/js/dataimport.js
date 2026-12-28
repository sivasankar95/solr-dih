solrAdminApp.controller('DataimportController', function($scope, $http, $routeParams, $timeout, Constants) {
  $scope.resetMenu('dataimport', Constants.IS_CORE_PAGE);

  // The second name is the one that solrconfig.xml files from Solr 8 use.
  var HANDLER_CLASSES = ['io.solrdih.plugin.DihRequestHandler',
    'org.apache.solr.handler.dataimport.DataImportHandler'];
  var core = encodeURIComponent($routeParams.core);
  var timer = null;
  var left = false;
  var cleans = {};
  var fixedClean = {};

  $scope.core = $routeParams.core;
  $scope.handlers = [];
  // As in Solr 8, Clean starts unchecked on this screen.
  $scope.form = {handler: null, command: 'full-import', entity: '', clean: false, commit: true, optimize: false};

  function fail(response) {
    var error = response.data && response.data.error;
    $scope.problem = (error && error.msg) || 'Solr did not answer (HTTP ' + response.status + ').';
  }

  function show(data) {
    $scope.state = data;
    $scope.messages = Object.keys(data.statusMessages || {})
      .filter(function(k) { return k !== ''; })
      .map(function(k) { return {label: k, value: data.statusMessages[k]}; });
    $scope.summary = (data.statusMessages || {})[''];
  }

  // POST keeps an import from being started by a link in another page.
  function send(params) {
    $timeout.cancel(timer);
    $scope.problem = null;
    params.wt = 'json';
    return $http({
      method: 'POST',
      url: core + $scope.form.handler,
      data: Object.keys(params).map(function(k) {
        return encodeURIComponent(k) + '=' + encodeURIComponent(params[k]);
      }).join('&'),
      headers: {'Content-Type': 'application/x-www-form-urlencoded'}
    }).then(function(r) {
      if (r.data.importResponse) { $scope.problem = r.data.importResponse; }
      show(r.data);
    }, fail).finally(poll);
  }

  // Polls while a run is active, and slowly otherwise so a run started by Jenkins appears.
  function poll() {
    if (left) { return; }
    $timeout.cancel(timer);
    timer = $timeout(function() {
      $http.get(core + $scope.form.handler, {params: {command: 'status', wt: 'json'}})
        .then(function(r) { show(r.data); }, fail)
        .finally(poll);
    }, $scope.state && $scope.state.status === 'busy' ? 1000 : 5000);
  }

  $scope.refresh = function() { send({command: 'status'}); };
  // Aborts only the run on the screen, never one that started after it.
  $scope.abort = function() { send({command: 'abort', run: $scope.state.run.id}); };
  $scope.reload = function() {
    $scope.config = null;
    send({command: 'reload-config'});
  };
  $scope.toggleConfig = function() {
    if ($scope.config) { $scope.config = null; return; }
    $http.get(core + $scope.form.handler, {
      params: {command: 'show-config'},
      transformResponse: function(text) { return text; }
    }).then(function(r) { $scope.config = r.data; }, function(r) {
      try { r.data = JSON.parse(r.data); } catch (e) { r.data = null; }
      fail(r);
    });
  };
  function selectHandler(name) {
    $scope.form.handler = name;
    $scope.cleansByDefault = cleans[$scope.form.handler];
    $scope.fixedClean = fixedClean[$scope.form.handler];
    $scope.form.clean = $scope.fixedClean === true;
    $scope.refresh();
  }
  $scope.execute = function() {
    $scope.confirming = false;
    var params = {command: $scope.form.command, clean: $scope.form.clean, commit: $scope.form.commit, optimize: $scope.form.optimize};
    if ($scope.form.entity) { params.entity = $scope.form.entity; }
    send(params);
  };
  $scope.changeCommand = function() {
    $scope.form.clean = $scope.fixedClean === true;
    $scope.confirming = false;
  };
  $scope.submit = function() {
    if ($scope.form.clean) { $scope.confirming = true; } else { $scope.execute(); }
  };

  $scope.$on('$destroy', function() {
    left = true;
    $timeout.cancel(timer);
  });

  $http.get(core + '/config/requestHandler', {params: {wt: 'json'}}).then(function(r) {
    var all = r.data.config.requestHandler;
    $scope.handlers = Object.keys(all).filter(function(name) {
      return HANDLER_CLASSES.indexOf(all[name]['class']) >= 0;
    }).sort();
    $scope.handlers.forEach(function(name) {
      var fixed = (all[name].invariants || {}).clean;
      fixedClean[name] = fixed === undefined ? null : String(fixed) === 'true';
      var clean = fixed === undefined ? (all[name].defaults || {}).clean : fixed;
      cleans[name] = clean === undefined || String(clean) === 'true';
    });
    $scope.loaded = true;
    if ($scope.handlers.length) {
      // The address names the handler, so that each one can be linked to and survives a reload.
      var asked = $scope.handlers.indexOf($routeParams.handler);
      selectHandler($scope.handlers[Math.max(asked, 0)]);
    }
  }, fail);
});
