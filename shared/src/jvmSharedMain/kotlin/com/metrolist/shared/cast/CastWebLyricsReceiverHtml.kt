package com.metrolist.shared.cast

internal object CastWebLyricsReceiverHtml {
    fun render(token: String): String = HTML_TEMPLATE.replace("__RECEIVER_TOKEN__", token)

    private const val HTML_TEMPLATE = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>Metrolist Web Lyrics</title>
<style>
  :root {
    --bg: #08090d;
    --fg: #ffffff;
    --muted: rgba(255, 255, 255, 0.42);
    --dim: rgba(255, 255, 255, 0.22);
    --accent: #ff4d6d;
    --panel: rgba(255, 255, 255, 0.07);
    --ease: cubic-bezier(0.22, 1, 0.36, 1);
  }
  * { box-sizing: border-box; margin: 0; padding: 0; }
  html, body {
    width: 100%;
    height: 100%;
    overflow: hidden;
    background: var(--bg);
    color: var(--fg);
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Noto Sans", sans-serif;
    -webkit-font-smoothing: antialiased;
  }
  .backdrop {
    position: fixed;
    inset: -12%;
    z-index: 0;
    pointer-events: none;
    overflow: hidden;
  }
  .bg-art {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    object-fit: cover;
    filter: blur(72px) saturate(1.55) brightness(0.45);
    transform: scale(1.22);
    opacity: 0;
    transition: opacity 0.9s ease;
    animation: auraDrift 26s ease-in-out infinite alternate;
  }
  .bg-art.ready { opacity: 1; }
  .scrim {
    position: fixed;
    inset: 0;
    z-index: 1;
    background:
      radial-gradient(circle at 22% 35%, rgba(255,255,255,0.06), transparent 55%),
      linear-gradient(120deg, rgba(6,7,11,0.72) 0%, rgba(6,7,11,0.48) 50%, rgba(6,7,11,0.82) 100%);
  }
  @keyframes auraDrift {
    0% { transform: scale(1.22) translate3d(-2%, -1%, 0) rotate(0deg); }
    100% { transform: scale(1.30) translate3d(2%, 2%, 0) rotate(4deg); }
  }
  .stage {
    position: relative;
    z-index: 2;
    width: 100%;
    height: 100%;
    padding: 5.5vh 5.5vw;
    display: grid;
    grid-template-columns: minmax(260px, 34%) 1fr;
    gap: 5vw;
    align-items: center;
  }
  .stage.no-lyrics {
    grid-template-columns: 1fr;
    justify-items: center;
    text-align: center;
  }
  .meta-col {
    display: flex;
    flex-direction: column;
    gap: 2.4vh;
    max-width: 480px;
    width: 100%;
  }
  .stage.no-lyrics .meta-col {
    align-items: center;
    max-width: 560px;
  }
  .art-wrap {
    position: relative;
    width: min(32vw, 380px);
    aspect-ratio: 1 / 1;
    border-radius: 22px;
    overflow: hidden;
    background: rgba(255,255,255,0.08);
    box-shadow: 0 28px 70px rgba(0, 0, 0, 0.62), 0 0 0 1px rgba(255,255,255,0.10);
    transition: transform 0.7s var(--ease), box-shadow 0.7s var(--ease);
  }
  .stage.is-playing .art-wrap {
    transform: scale(1.0);
  }
  .stage:not(.is-playing) .art-wrap {
    transform: scale(0.94);
    opacity: 0.88;
  }
  .stage.no-lyrics .art-wrap {
    width: min(34vh, 360px);
  }
  .cover-art {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
    opacity: 0;
    transition: opacity 0.45s ease;
  }
  .cover-art.ready { opacity: 1; }
  .art-fallback {
    position: absolute;
    inset: 0;
    display: flex;
    align-items: center;
    justify-content: center;
    font-size: 64px;
    color: rgba(255,255,255,0.35);
    background: linear-gradient(135deg, rgba(255,255,255,0.12), rgba(255,255,255,0.02));
  }
  .track-info {
    display: flex;
    flex-direction: column;
    gap: 0.7vh;
  }
  .title {
    font-size: clamp(24px, 2.7vw, 40px);
    font-weight: 700;
    line-height: 1.15;
    letter-spacing: -0.02em;
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }
  .artist {
    font-size: clamp(16px, 1.55vw, 24px);
    font-weight: 500;
    color: rgba(255,255,255,0.74);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .album {
    font-size: clamp(13px, 1.1vw, 17px);
    color: rgba(255,255,255,0.48);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .progress-wrap {
    width: 100%;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .progress-bar {
    width: 100%;
    height: 6px;
    border-radius: 999px;
    background: rgba(255,255,255,0.16);
    overflow: hidden;
  }
  .progress-fill {
    height: 100%;
    width: 0%;
    border-radius: 999px;
    background: rgba(255,255,255,0.92);
    transition: width 0.12s linear;
  }
  .time-row {
    display: flex;
    justify-content: space-between;
    align-items: center;
    font-size: clamp(12px, 1vw, 15px);
    font-variant-numeric: tabular-nums;
    color: rgba(255,255,255,0.56);
  }
  .status-pill {
    padding: 3px 10px;
    border-radius: 6px;
    background: rgba(255,255,255,0.10);
    font-size: 11px;
    font-weight: 600;
    letter-spacing: 0.08em;
    text-transform: uppercase;
    color: rgba(255,255,255,0.78);
  }
  .lyrics-col {
    position: relative;
    height: 84vh;
    overflow: hidden;
    -webkit-mask-image: linear-gradient(180deg, transparent 0%, #000 14%, #000 84%, transparent 100%);
    mask-image: linear-gradient(180deg, transparent 0%, #000 14%, #000 84%, transparent 100%);
  }
  .stage.no-lyrics .lyrics-col {
    display: none;
  }
  .lyrics-track {
    position: relative;
    width: 100%;
    padding: 34vh 0 42vh 0;
    will-change: transform;
    transition: transform 0.62s var(--ease);
  }
  .lyric-line {
    padding: 1.5vh 0;
    transform-origin: left center;
    transform: scale(0.93);
    opacity: 0.28;
    filter: blur(1.2px);
    transition:
      transform 0.52s var(--ease),
      opacity 0.45s ease,
      filter 0.45s ease;
  }
  .lyric-line.near {
    opacity: 0.52;
    filter: blur(0px);
    transform: scale(0.96);
  }
  .lyric-line.past {
    opacity: 0.22;
    filter: blur(1px);
  }
  .lyric-line.active {
    opacity: 1;
    filter: blur(0px);
    transform: scale(1.0);
  }
  .lyric-line.bg-line {
    font-size: 0.82em;
    opacity: 0.24;
  }
  .lyric-line.bg-line.active {
    opacity: 0.84;
  }
  .line-main {
    font-size: clamp(28px, 3.4vw, 52px);
    font-weight: 700;
    line-height: 1.24;
    letter-spacing: -0.02em;
    color: rgba(255, 255, 255, 0.36);
  }
  .lyric-line.active .line-main.plain-line {
    color: #ffffff;
    text-shadow: 0 0 28px rgba(255,255,255,0.22);
  }
  .word {
    display: inline-block;
    --p: 0%;
    color: rgba(255, 255, 255, 0.34);
    background-image: linear-gradient(90deg, #ffffff var(--p), rgba(255, 255, 255, 0.34) var(--p));
    -webkit-background-clip: text;
    background-clip: text;
    -webkit-text-fill-color: transparent;
    transition: transform 0.24s var(--ease), filter 0.24s ease;
    will-change: transform;
  }
  .lyric-line.active .word.word-active {
    transform: translate3d(0, -2px, 0) scale(1.03);
    filter: drop-shadow(0 0 14px rgba(255, 255, 255, 0.35));
  }
  .lyric-line.past .word,
  .lyric-line.active .word.word-done {
    --p: 100%;
  }
  .sub {
    margin-top: 0.6vh;
    font-size: clamp(15px, 1.45vw, 22px);
    font-weight: 500;
    line-height: 1.3;
    color: rgba(255, 255, 255, 0.52);
  }
  .lyric-line.active .sub {
    color: rgba(255, 255, 255, 0.78);
  }
  .sub.translated {
    font-style: normal;
    color: rgba(255, 255, 255, 0.44);
  }
  .lyric-line.active .sub.translated {
    color: rgba(255, 255, 255, 0.68);
  }
</style>
</head>
<body>
  <div class="backdrop">
    <img id="bgArt" class="bg-art" alt="">
  </div>
  <div class="scrim"></div>
  <main id="stage" class="stage no-lyrics">
    <section class="meta-col">
      <div class="art-wrap">
        <div id="artFallback" class="art-fallback">&#9835;</div>
        <img id="coverArt" class="cover-art" alt="">
      </div>
      <div class="track-info">
        <div id="title" class="title">Connecting...</div>
        <div id="artist" class="artist">Metrolist Live Web Receiver</div>
        <div id="album" class="album"></div>
      </div>
      <div class="progress-wrap">
        <div class="progress-bar"><div id="progressFill" class="progress-fill"></div></div>
        <div class="time-row">
          <span id="timeCurrent">0:00</span>
          <span id="statusBadge" class="status-pill">Live</span>
          <span id="timeTotal">0:00</span>
        </div>
      </div>
    </section>
    <section id="lyricsViewport" class="lyrics-col">
      <div id="lyricsTrack" class="lyrics-track"></div>
    </section>
  </main>
  <audio id="audio" preload="auto"></audio>

<script>
(function() {
  var TOKEN = "__RECEIVER_TOKEN__";
  var STATE_URL = "/receiver/" + TOKEN + "/state";
  var REPORT_URL = "/receiver/" + TOKEN + "/report";

  var audio = document.getElementById("audio");
  var stage = document.getElementById("stage");
  var bgArt = document.getElementById("bgArt");
  var coverArt = document.getElementById("coverArt");
  var artFallback = document.getElementById("artFallback");
  var titleEl = document.getElementById("title");
  var artistEl = document.getElementById("artist");
  var albumEl = document.getElementById("album");
  var progressFill = document.getElementById("progressFill");
  var timeCurrentEl = document.getElementById("timeCurrent");
  var timeTotalEl = document.getElementById("timeTotal");
  var statusBadge = document.getElementById("statusBadge");
  var lyricsViewport = document.getElementById("lyricsViewport");
  var lyricsTrack = document.getElementById("lyricsTrack");

  var state = {
    gen: -1,
    mediaGen: -1,
    cmdSeq: 0,
    durationMs: 0,
    offsetMs: 0,
    hasSynced: false,
    lines: [],
    lineNodes: [],
    wordRefs: [],
    activeLineIdx: -2,
    pendingSeekSec: null,
    desiredPlaying: false,
    lastArtwork: null
  };

  coverArt.addEventListener("load", function() {
    coverArt.classList.add("ready");
    artFallback.style.display = "none";
  });
  coverArt.addEventListener("error", function() {
    coverArt.classList.remove("ready");
    artFallback.style.display = "flex";
  });
  bgArt.addEventListener("load", function() {
    bgArt.classList.add("ready");
  });
  bgArt.addEventListener("error", function() {
    bgArt.classList.remove("ready");
  });

  function formatMs(ms) {
    var totalSec = Math.max(0, Math.floor((ms || 0) / 1000));
    var mins = Math.floor(totalSec / 60);
    var secs = totalSec % 60;
    return mins + ":" + (secs < 10 ? "0" : "") + secs;
  }

  function renderLyrics(lines, hasSynced) {
    lyricsTrack.innerHTML = "";
    state.lineNodes = [];
    state.wordRefs = [];
    state.activeLineIdx = -2;
    lyricsTrack.style.transform = "translate3d(0, 0px, 0)";

    if (!hasSynced || !lines || lines.length === 0) {
      stage.classList.add("no-lyrics");
      return;
    }
    stage.classList.remove("no-lyrics");

    var frag = document.createDocumentFragment();
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i];
      var row = document.createElement("div");
      row.className = "lyric-line" + (line.isBackground ? " bg-line" : "");

      var main = document.createElement("div");
      var hasWords = line.words && line.words.length > 0;
      main.className = "line-main" + (hasWords ? "" : " plain-line");

      var wordsForLine = [];
      if (hasWords) {
        for (var w = 0; w < line.words.length; w++) {
          var wordObj = line.words[w];
          var span = document.createElement("span");
          span.className = "word";
          span.textContent = wordObj.text;
          main.appendChild(span);
          if (wordObj.hasTrailingSpace && w < line.words.length - 1) {
            main.appendChild(document.createTextNode(" "));
          }
          wordsForLine.push({
            el: span,
            startMs: wordObj.startMs,
            endMs: wordObj.endMs,
            lastP: -1,
            state: 0
          });
        }
      } else {
        main.textContent = line.text || "";
      }
      row.appendChild(main);

      if (line.romanizedText) {
        var rom = document.createElement("div");
        rom.className = "sub romanized";
        rom.textContent = line.romanizedText;
        row.appendChild(rom);
      }
      if (line.translatedText) {
        var tr = document.createElement("div");
        tr.className = "sub translated";
        tr.textContent = line.translatedText;
        row.appendChild(tr);
      }

      frag.appendChild(row);
      state.lineNodes.push(row);
      state.wordRefs.push(wordsForLine);
    }
    lyricsTrack.appendChild(frag);
  }

  function applyTrack(data) {
    state.gen = data.gen;
    state.mediaGen = data.mediaGeneration;
    state.cmdSeq = data.cmdSeq || 0;
    state.durationMs = data.durationMs || 0;
    state.offsetMs = (data.lyrics && data.lyrics.offsetMs) || 0;
    state.hasSynced = Boolean(data.lyrics && data.lyrics.hasSyncedLyrics);
    state.lines = (data.lyrics && data.lyrics.lines) || [];
    state.desiredPlaying = Boolean(data.autoplay);

    titleEl.textContent = data.title || "Metrolist";
    artistEl.textContent = data.artist || "";
    albumEl.textContent = data.album || "";
    timeTotalEl.textContent = formatMs(state.durationMs);

    var art = data.artworkUrl || "";
    if (art !== state.lastArtwork) {
      state.lastArtwork = art;
      if (art) {
        coverArt.classList.remove("ready");
        bgArt.classList.remove("ready");
        coverArt.src = art;
        bgArt.src = art;
      } else {
        coverArt.removeAttribute("src");
        bgArt.removeAttribute("src");
        coverArt.classList.remove("ready");
        bgArt.classList.remove("ready");
        artFallback.style.display = "flex";
      }
    }

    renderLyrics(state.lines, state.hasSynced);

    state.pendingSeekSec = data.positionMs && data.positionMs > 400 ? data.positionMs / 1000 : null;
    if (data.audioUrl) {
      audio.src = data.audioUrl;
      audio.load();
      if (state.desiredPlaying) {
        audio.play().catch(function() {});
      }
    }
    sendReport(true);
  }

  function applyCommand(data) {
    state.cmdSeq = data.cmdSeq;
    var cmd = data.command;
    if (cmd === "PLAY") {
      state.desiredPlaying = true;
      audio.play().catch(function() {});
    } else if (cmd === "PAUSE") {
      state.desiredPlaying = false;
      audio.pause();
    } else if (cmd === "SEEK") {
      var targetSec = Math.max(0, (data.seekPositionMs || 0) / 1000);
      if (audio.readyState >= 1) {
        audio.currentTime = targetSec;
      } else {
        state.pendingSeekSec = targetSec;
      }
    }
    sendReport(true);
  }

  audio.addEventListener("loadedmetadata", function() {
    if (state.pendingSeekSec !== null) {
      try {
        audio.currentTime = state.pendingSeekSec;
      } catch (e) {}
      state.pendingSeekSec = null;
    }
    if (state.desiredPlaying && audio.paused) {
      audio.play().catch(function() {});
    }
    sendReport(true);
  });

  audio.addEventListener("canplay", function() {
    if (state.desiredPlaying && audio.paused && !audio.ended) {
      audio.play().catch(function() {});
    }
    sendReport(true);
  });

  ["play", "pause", "playing", "waiting", "seeking", "seeked", "ended", "error"].forEach(function(evt) {
    audio.addEventListener(evt, function() {
      sendReport(true);
    });
  });

  function pollState() {
    var url = STATE_URL + "?gen=" + encodeURIComponent(state.gen) + "&cmd=" + encodeURIComponent(state.cmdSeq);
    fetch(url, { cache: "no-store" })
      .then(function(res) { return res.ok ? res.json() : null; })
      .then(function(data) {
        if (!data || data.unchanged) return;
        if (data.gen !== state.gen) {
          applyTrack(data);
        } else if (data.cmdSeq !== state.cmdSeq) {
          applyCommand(data);
        }
      })
      .catch(function() {});
  }

  var lastReportSentAt = 0;
  function sendReport(force) {
    var now = Date.now();
    if (!force && now - lastReportSentAt < 420) return;
    if (state.mediaGen < 0) return;
    lastReportSentAt = now;
    var durMs = Number.isFinite(audio.duration) && audio.duration > 0
      ? Math.round(audio.duration * 1000)
      : state.durationMs;
    var posMs = Math.round((audio.currentTime || 0) * 1000);
    var playing = !audio.paused && !audio.ended;
    var buffering = !audio.ended && playing && audio.readyState < 3;
    var payload = {
      mediaGeneration: state.mediaGen,
      positionMs: posMs,
      durationMs: durMs,
      isPlaying: playing,
      isBuffering: buffering,
      hasEnded: Boolean(audio.ended),
      error: audio.error ? String(audio.error.code || "MEDIA_ERROR") : null
    };
    fetch(REPORT_URL, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload),
      keepalive: true
    }).catch(function() {});
  }

  function findActiveLine(lyricPosMs) {
    var lines = state.lines;
    var lo = 0;
    var hi = lines.length - 1;
    var ans = -1;
    while (lo <= hi) {
      var mid = (lo + hi) >> 1;
      if (lines[mid].startMs <= lyricPosMs) {
        ans = mid;
        lo = mid + 1;
      } else {
        hi = mid - 1;
      }
    }
    return ans;
  }

  function centerActiveLine(idx) {
    if (idx < 0 || idx >= state.lineNodes.length) {
      lyricsTrack.style.transform = "translate3d(0, 0px, 0)";
      return;
    }
    var node = state.lineNodes[idx];
    var vpH = lyricsViewport.clientHeight || 600;
    var targetY = -(node.offsetTop - vpH * 0.36 + node.offsetHeight * 0.5);
    lyricsTrack.style.transform = "translate3d(0, " + Math.round(targetY) + "px, 0)";
  }

  function tick() {
    var durMs = Number.isFinite(audio.duration) && audio.duration > 0
      ? Math.round(audio.duration * 1000)
      : state.durationMs;
    var posMs = Math.round((audio.currentTime || 0) * 1000);
    var playing = !audio.paused && !audio.ended;
    var buffering = !audio.ended && playing && audio.readyState < 3;

    if (playing) stage.classList.add("is-playing");
    else stage.classList.remove("is-playing");

    if (audio.ended) statusBadge.textContent = "Ended";
    else if (buffering) statusBadge.textContent = "Buffering";
    else if (playing) statusBadge.textContent = "Live";
    else statusBadge.textContent = "Paused";

    timeCurrentEl.textContent = formatMs(posMs);
    if (durMs > 0) {
      timeTotalEl.textContent = formatMs(durMs);
      progressFill.style.width = Math.min(100, Math.max(0, (posMs / durMs) * 100)).toFixed(2) + "%";
    } else {
      progressFill.style.width = "0%";
    }

    if (state.hasSynced && state.lines.length > 0) {
      var lyricPos = posMs + state.offsetMs;
      var activeIdx = findActiveLine(lyricPos);
      if (activeIdx !== state.activeLineIdx) {
        state.activeLineIdx = activeIdx;
        for (var i = 0; i < state.lineNodes.length; i++) {
          var node = state.lineNodes[i];
          var cls = "lyric-line";
          if (state.lines[i].isBackground) cls += " bg-line";
          if (i === activeIdx) cls += " active";
          else if (i < activeIdx) cls += " past";
          if (Math.abs(i - activeIdx) === 1) cls += " near";
          node.className = cls;
        }
        centerActiveLine(activeIdx);
      }

      var checkStart = Math.max(0, activeIdx - 1);
      var checkEnd = Math.min(state.lines.length - 1, activeIdx + 1);
      for (var li = checkStart; li <= checkEnd; li++) {
        var words = state.wordRefs[li];
        if (!words || words.length === 0) continue;
        for (var wi = 0; wi < words.length; wi++) {
          var wd = words[wi];
          var spanMs = Math.max(1, wd.endMs - wd.startMs);
          var rawP = (lyricPos - wd.startMs) / spanMs;
          var pct = rawP <= 0 ? 0 : rawP >= 1 ? 100 : Math.round(rawP * 100);
          if (pct !== wd.lastP) {
            wd.lastP = pct;
            wd.el.style.setProperty("--p", pct + "%");
          }
          var nextState = rawP >= 1 ? 2 : (rawP > 0 ? 1 : 0);
          if (nextState !== wd.state) {
            wd.state = nextState;
            wd.el.className = nextState === 1 ? "word word-active" : (nextState === 2 ? "word word-done" : "word");
          }
        }
      }
    }

    requestAnimationFrame(tick);
  }

  pollState();
  setInterval(pollState, 240);
  setInterval(function() { sendReport(false); }, 450);
  requestAnimationFrame(tick);

  // Optional non-blocking Cast Receiver v2 keepalive when running inside Chromecast shell.
  try {
    var s = document.createElement("script");
    s.async = true;
    s.src = "https://www.gstatic.com/cast/sdk/libs/receiver/2.0.0/cast_receiver.js";
    s.onload = function() {
      try {
        if (window.cast && cast.receiver && cast.receiver.CastReceiverManager) {
          var mgr = cast.receiver.CastReceiverManager.getInstance();
          mgr.start({ statusText: "Metrolist Web Lyrics" });
        }
      } catch (e) {}
    };
    document.head.appendChild(s);
  } catch (e) {}
})();
</script>
</body>
</html>
"""
}
