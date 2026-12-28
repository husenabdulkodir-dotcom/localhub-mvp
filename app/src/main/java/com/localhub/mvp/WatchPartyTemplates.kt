package com.localhub.mvp

object WatchPartyTemplates {
    fun buildYoutubeHtml(videoId: String): String {
        val safeId = videoId.replace(Regex("[^A-Za-z0-9_-]"), "")
        return """
<!DOCTYPE html>
<html>
<head>
<meta name="viewport" content="width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no">
<meta name="referrer" content="strict-origin-when-cross-origin">
<style>html,body,#player{margin:0;padding:0;width:100%;height:100%;background:#000;overflow:hidden;}</style>
</head>
<body>
<div id="player"></div>
<script src="https://www.youtube.com/iframe_api"></script>
<script>
var ytPlayer = null; var pendingPlay = false; var pendingSec = -1;
function onYouTubeIframeAPIReady() {
  ytPlayer = new YT.Player('player', {
    width: '100%', height: '100%', videoId: '$safeId',
    playerVars: { playsinline: 1, controls: 1, rel: 0, modestbranding: 1, enablejsapi: 1, origin: 'https://www.youtube.com' },
    events: {
      onReady: function(e) {
        if (window.AndroidBridge) window.AndroidBridge.onReady(e.target.getDuration() || 0);
        if (pendingSec >= 0) e.target.seekTo(pendingSec, true);
        if (pendingPlay) e.target.playVideo();
      },
      onStateChange: function(e) {
        if (!window.AndroidBridge) return;
        var t = (e.target.getCurrentTime && e.target.getCurrentTime()) || 0;
        if (e.data === 1) window.AndroidBridge.onPlayerEvent('PLAY', t);
        else if (e.data === 2) window.AndroidBridge.onPlayerEvent('PAUSE', t);
      },
      onError: function(e) {
        if (!window.AndroidBridge) return;
        if (e.data === 101 || e.data === 150 || e.data === 153) window.AndroidBridge.onYoutubeEmbedFailed('$safeId');
        else window.AndroidBridge.onStatus('YouTube error code: ' + e.data);
      }
    }
  });
}
window.__lhPlay = function(sec) {
  if (!ytPlayer || !ytPlayer.playVideo) { pendingPlay = true; pendingSec = sec; return -1; }
  if (sec >= 0 && Math.abs((ytPlayer.getCurrentTime() || 0) - sec) > 1.5) ytPlayer.seekTo(sec, true);
  ytPlayer.playVideo(); return ytPlayer.getCurrentTime() || 0;
};
window.__lhPause = function(sec) {
  if (!ytPlayer || !ytPlayer.pauseVideo) { pendingPlay = false; pendingSec = sec; return -1; }
  ytPlayer.pauseVideo();
  if (sec >= 0 && Math.abs((ytPlayer.getCurrentTime() || 0) - sec) > 1.5) ytPlayer.seekTo(sec, true);
  return ytPlayer.getCurrentTime() || 0;
};
window.__lhSeek = function(sec) {
  if (!ytPlayer || !ytPlayer.seekTo) { pendingSec = sec; return -1; }
  if (sec >= 0) ytPlayer.seekTo(sec, true);
  return ytPlayer.getCurrentTime() || 0;
};
window.__lhPos = function() {
  return (ytPlayer && ytPlayer.getCurrentTime) ? (ytPlayer.getCurrentTime() || 0) : -1;
};
</script>
</body>
</html>
""".trimIndent()
    }

    val WEB_INJECT_JS: String = """
(function() {
  if (window.__lhInstalled) return;
  window.__lhInstalled = true;
  function getVid() {
    var vs = Array.prototype.slice.call(document.querySelectorAll('video'));
    if (!vs.length) return null;
    vs.sort(function(a, b) {
      var ra = a.getBoundingClientRect(); var rb = b.getBoundingClientRect();
      return (rb.width * rb.height) - (ra.width * ra.height);
    });
    return vs[0];
  }
  function attach(v) {
    if (!v || v.__lhBound) return;
    v.__lhBound = true;
    if (window.AndroidBridge) window.AndroidBridge.onStatus('Video HTML5 terdeteksi');
    v.addEventListener('play', function() {
      if (window.AndroidBridge) window.AndroidBridge.onPlayerEvent('PLAY', v.currentTime || 0);
    });
    v.addEventListener('pause', function() {
      if (window.AndroidBridge) window.AndroidBridge.onPlayerEvent('PAUSE', v.currentTime || 0);
    });
    v.addEventListener('seeked', function() {
      if (window.AndroidBridge) window.AndroidBridge.onPlayerEvent('SEEK', v.currentTime || 0);
    });
    v.addEventListener('loadedmetadata', function() {
      if (window.AndroidBridge) window.AndroidBridge.onReady(v.duration || 0);
    });
  }
  window.__lhPlay = function(sec) {
    var v = getVid(); if (!v) return -1;
    if (sec >= 0 && Math.abs((v.currentTime || 0) - sec) > 1.5) v.currentTime = sec;
    var p = v.play(); if (p && p.catch) p.catch(function(){});
    return v.currentTime || 0;
  };
  window.__lhPause = function(sec) {
    var v = getVid(); if (!v) return -1;
    v.pause();
    if (sec >= 0 && Math.abs((v.currentTime || 0) - sec) > 1.5) v.currentTime = sec;
    return v.currentTime || 0;
  };
  window.__lhSeek = function(sec) {
    var v = getVid(); if (!v) return -1;
    if (sec >= 0) v.currentTime = sec;
    return v.currentTime || 0;
  };
  window.__lhPos = function() {
    var v = getVid(); return v ? (v.currentTime || 0) : -1;
  };
  setInterval(function() { attach(getVid()); }, 1500);
  attach(getVid());
})();
""".trimIndent()
}
