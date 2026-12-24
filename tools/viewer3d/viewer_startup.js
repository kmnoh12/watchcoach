// Runs before the module graph, including on WebViews that cannot parse import maps.
(function () {
  var params = new URLSearchParams(location.search);
  var exercise = params.has("ex");
  var nav = Number(params.get("nav"));
  var status = "loading";
  var firstFrameSent = false;
  var timeout = setTimeout(failed, 15000);
  window.viewerStartup = {
    ready: function () {
      if (status === "failed") return false;
      clearTimeout(timeout);
      status = "ready";
      return true;
    },
    frame: function () {
      if (status !== "ready" || firstFrameSent) return;
      firstFrameSent = true;
      if (window.WatchCoachViewer) window.WatchCoachViewer.firstFrame(nav);
    },
    failed: failed
  };
  function failed() {
    if (status !== "loading") return;
    status = "failed";
    clearTimeout(timeout);
    window.__pendingTransition = null;
    if (window.WatchCoachViewer) window.WatchCoachViewer.failed(nav);
    var empty = document.getElementById("empty");
    if (!empty) return;
    var key = exercise ? "viewer_load_error" : "stats_body_mismatch";
    var lang = params.get("lang");
    empty.textContent = exercise ? "운동 동작을 불러오지 못했어요" : "통계 인체 모델 불일치";
    empty.style.display = "flex";
    if (lang) fetch("i18n.json").then(function (r) { return r.json(); }).then(function (text) {
      empty.textContent = (text[lang] || text.en)[key].replace(/ · $/, "");
    }).catch(function () {
      empty.textContent = exercise ? "Couldn't load the exercise motion" : "Couldn't load the body model";
    });
  }
  addEventListener("error", function (event) {
    if (event instanceof ErrorEvent || (event.target && event.target.type === "module")) failed();
  }, true);
  // Older engines can recognise modules without supporting import maps.
  if (!window.HTMLScriptElement.supports || !HTMLScriptElement.supports("importmap")) failed();
})();
