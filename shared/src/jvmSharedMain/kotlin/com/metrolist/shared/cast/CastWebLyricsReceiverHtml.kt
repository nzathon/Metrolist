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
    transition: opacity 0.9s ease, filter 0.6s ease;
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
    transition: background 0.6s ease;
  }
  @keyframes auraDrift {
    0% { transform: scale(1.22) translate3d(-2%, -1%, 0) rotate(0deg); }
    100% { transform: scale(1.30) translate3d(2%, 2%, 0) rotate(4deg); }
  }
  @keyframes vinylSpin {
    from { transform: rotate(0deg); }
    to { transform: rotate(360deg); }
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
    transition: transform 0.7s var(--ease), box-shadow 0.7s var(--ease), border-radius 0.5s var(--ease);
    flex-shrink: 0;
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
  .vinyl-disc {
    display: none;
    position: relative;
    width: min(32vw, 390px);
    aspect-ratio: 1 / 1;
    border-radius: 50%;
    background:
      radial-gradient(circle at center, #111 0 14%, rgba(255,255,255,0.18) 14.5%, transparent 15.5%),
      repeating-radial-gradient(circle at center, #15171d 0 4px, #1d2029 4px 6px, #101217 6px 9px);
    box-shadow: 0 28px 72px rgba(0, 0, 0, 0.72), 0 0 0 1px rgba(255,255,255,0.12);
    align-items: center;
    justify-content: center;
    animation: vinylSpin 14s linear infinite;
    animation-play-state: paused;
    flex-shrink: 0;
  }
  .stage.is-playing .vinyl-disc {
    animation-play-state: running;
  }
  .vinyl-label {
    width: 44%;
    height: 44%;
    border-radius: 50%;
    overflow: hidden;
    position: relative;
    box-shadow: 0 0 0 4px rgba(15,15,20,0.85), 0 0 0 5px rgba(255,255,255,0.16);
    background: rgba(255,255,255,0.10);
  }
  .vinyl-label img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
  }
  .vinyl-spindle {
    position: absolute;
    left: 50%;
    top: 50%;
    width: 16px;
    height: 16px;
    border-radius: 50%;
    background: #0a0b0f;
    border: 2px solid rgba(255,255,255,0.45);
    transform: translate(-50%, -50%);
    z-index: 3;
  }

  .track-info {
    display: flex;
    flex-direction: column;
    gap: 0.7vh;
    min-width: 0;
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
    gap: 10px;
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
    white-space: nowrap;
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
    opacity: 0.54;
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
    color: rgba(255, 255, 255, 0.44);
  }
  .lyric-line.active .sub.translated {
    color: rgba(255, 255, 255, 0.68);
  }

  /* Theme: FULL LYRICS */
  .stage.theme-full_lyrics:not(.no-lyrics) {
    grid-template-columns: 1fr;
    grid-template-rows: auto 1fr;
    gap: 2.2vh;
    padding: 4vh 6vw 5vh 6vw;
    align-items: stretch;
  }
  .stage.theme-full_lyrics:not(.no-lyrics) .meta-col {
    max-width: 100%;
    flex-direction: row;
    align-items: center;
    gap: 18px;
    padding: 12px 18px;
    border-radius: 18px;
    background: rgba(255,255,255,0.07);
    backdrop-filter: blur(18px);
  }
  .stage.theme-full_lyrics:not(.no-lyrics) .art-wrap {
    width: 56px;
    height: 56px;
    border-radius: 12px;
    box-shadow: 0 8px 20px rgba(0,0,0,0.4);
  }
  .stage.theme-full_lyrics:not(.no-lyrics) .art-fallback {
    font-size: 24px;
  }
  .stage.theme-full_lyrics:not(.no-lyrics) .track-info {
    flex: 1;
    gap: 2px;
  }
  .stage.theme-full_lyrics:not(.no-lyrics) .title {
    font-size: clamp(17px, 1.7vw, 24px);
    -webkit-line-clamp: 1;
  }
  .stage.theme-full_lyrics:not(.no-lyrics) .artist {
    font-size: clamp(13px, 1.2vw, 17px);
  }
  .stage.theme-full_lyrics:not(.no-lyrics) .album {
    display: none;
  }
  .stage.theme-full_lyrics:not(.no-lyrics) .progress-wrap {
    width: min(26vw, 300px);
    flex-shrink: 0;
  }
  .stage.theme-full_lyrics:not(.no-lyrics) .lyrics-col {
    height: 100%;
  }
  .stage.theme-full_lyrics:not(.no-lyrics) .lyric-line {
    text-align: center;
    transform-origin: center center;
    padding: 2vh 2vw;
  }
  .stage.theme-full_lyrics:not(.no-lyrics) .line-main {
    font-size: clamp(32px, 4.3vw, 64px);
  }

  /* Theme: MINIMAL */
  .stage.theme-minimal:not(.no-lyrics) {
    grid-template-columns: 1fr;
    grid-template-rows: auto 1fr;
    gap: 2vh;
    padding: 4.5vh 7vw;
    align-items: stretch;
  }
  .stage.theme-minimal:not(.no-lyrics) .meta-col {
    max-width: 100%;
    flex-direction: row;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
  }
  .stage.theme-minimal:not(.no-lyrics) .art-wrap {
    display: none;
  }
  .stage.theme-minimal:not(.no-lyrics) .track-info {
    gap: 2px;
  }
  .stage.theme-minimal:not(.no-lyrics) .title {
    font-size: clamp(16px, 1.5vw, 22px);
    color: rgba(255,255,255,0.75);
    -webkit-line-clamp: 1;
  }
  .stage.theme-minimal:not(.no-lyrics) .artist {
    font-size: clamp(13px, 1.1vw, 16px);
    color: rgba(255,255,255,0.45);
  }
  .stage.theme-minimal:not(.no-lyrics) .album {
    display: none;
  }
  .stage.theme-minimal:not(.no-lyrics) .progress-wrap {
    width: min(22vw, 240px);
  }
  .stage.theme-minimal:not(.no-lyrics) .lyrics-col {
    height: 100%;
  }
  .stage.theme-minimal:not(.no-lyrics) .lyric-line {
    text-align: center;
    transform-origin: center center;
    opacity: 0;
    filter: blur(2px);
  }
  .stage.theme-minimal:not(.no-lyrics) .lyric-line.near {
    opacity: 0.36;
    filter: blur(0px);
  }
  .stage.theme-minimal:not(.no-lyrics) .lyric-line.active {
    opacity: 1;
    filter: blur(0px);
  }
  .stage.theme-minimal:not(.no-lyrics) .line-main {
    font-size: clamp(30px, 4.1vw, 60px);
    font-weight: 600;
  }

  /* Theme: VINYL */
  .stage.theme-vinyl .art-wrap {
    display: none;
  }
  .stage.theme-vinyl .vinyl-disc {
    display: flex;
  }
  .stage.theme-vinyl.no-lyrics .vinyl-disc {
    width: min(36vh, 380px);
  }

  /* Companion mode floating theme bar */
  .companion-bar {
    position: fixed;
    right: 16px;
    bottom: 16px;
    z-index: 20;
    display: none;
    align-items: center;
    gap: 6px;
    padding: 6px;
    border-radius: 14px;
    background: rgba(15, 17, 24, 0.78);
    border: 1px solid rgba(255,255,255,0.14);
    backdrop-filter: blur(16px);
  }
  .companion-bar.visible {
    display: flex;
    flex-wrap: wrap;
    max-width: calc(100vw - 32px);
  }
  .theme-btn {
    border: 0;
    background: transparent;
    color: rgba(255,255,255,0.7);
    font-size: 12px;
    font-weight: 600;
    padding: 6px 11px;
    border-radius: 9px;
    cursor: pointer;
    transition: background 0.2s ease, color 0.2s ease;
  }
  .theme-btn.active {
    background: rgba(255,255,255,0.9);
    color: #0b0d12;
  }

  @media (max-width: 820px) {
    .stage:not(.no-lyrics) {
      grid-template-columns: 1fr;
      grid-template-rows: auto 1fr;
      gap: 16px;
      padding: 20px 20px 72px 20px;
      align-items: stretch;
    }
    .stage:not(.no-lyrics) .meta-col {
      max-width: 100%;
      flex-direction: row;
      flex-wrap: wrap;
      align-items: center;
      gap: 12px;
    }
    .stage:not(.no-lyrics) .art-wrap {
      width: 56px;
      height: 56px;
      border-radius: 12px;
    }
    .stage:not(.no-lyrics) .art-fallback {
      font-size: 22px;
    }
    .stage.theme-vinyl:not(.no-lyrics) .vinyl-disc {
      width: 60px;
      height: 60px;
    }
    .stage:not(.no-lyrics) .vinyl-spindle {
      width: 6px;
      height: 6px;
      border-width: 1px;
    }
    .stage:not(.no-lyrics) .track-info {
      flex: 1;
      min-width: 160px;
    }
    .stage:not(.no-lyrics) .title {
      font-size: 18px;
      -webkit-line-clamp: 1;
    }
    .stage:not(.no-lyrics) .artist {
      font-size: 14px;
    }
    .stage:not(.no-lyrics) .album {
      display: none;
    }
    .stage:not(.no-lyrics) .progress-wrap {
      width: 100%;
    }
    .stage:not(.no-lyrics) .lyrics-col {
      height: 100%;
    }
    .line-main {
      font-size: clamp(22px, 6vw, 32px) !important;
    }
    .sub {
      font-size: 14px !important;
    }
  }
</style>
</head>
<body>
  <div class="backdrop">
    <img id="bgArt" class="bg-art" alt="">
  </div>
  <div class="scrim"></div>
  <main id="stage" class="stage theme-split no-lyrics">
    <section class="meta-col">
      <div class="art-wrap">
        <div id="artFallback" class="art-fallback">&#9835;</div>
        <img id="coverArt" class="cover-art" alt="">
      </div>
      <div class="vinyl-disc">
        <div class="vinyl-label">
          <img id="vinylArt" alt="">
        </div>
        <div class="vinyl-spindle"></div>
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

  <div id="companionBar" class="companion-bar">
    <button class="theme-btn" data-theme="split">Split</button>
    <button class="theme-btn" data-theme="full_lyrics">Full</button>
    <button class="theme-btn" data-theme="minimal">Minimal</button>
    <button class="theme-btn" data-theme="vinyl">Vinyl</button>
  </div>

  <audio id="audio" preload="auto"></audio>

<script>
(function() {
  var TOKEN = "__RECEIVER_TOKEN__";
  var READ_ONLY = /[?&](readonly=1|mode=view)\b/.test(window.location.search || "");
  var STATE_URL = "/receiver/" + TOKEN + "/state";
  var REPORT_URL = "/receiver/" + TOKEN + "/report";

  var audio = document.getElementById("audio");
  var stage = document.getElementById("stage");
  var bgArt = document.getElementById("bgArt");
  var coverArt = document.getElementById("coverArt");
  var vinylArt = document.getElementById("vinylArt");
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
  var companionBar = document.getElementById("companionBar");
  var themeBtns = companionBar.querySelectorAll(".theme-btn");

  var VALID_THEMES = { split: true, full_lyrics: true, minimal: true, vinyl: true };

  var state = {
    gen: -1,
    mediaGen: -1,
    cmdSeq: 0,
    themeSeq: -1,
    theme: "split",
    durationMs: 0,
    offsetMs: 0,
    hasSynced: false,
    lines: [],
    lineNodes: [],
    wordRefs: [],
    activeLineIdx: -2,
    pendingSeekSec: null,
    desiredPlaying: false,
    lastArtwork: null,
    companionPosMs: 0,
    companionPlaying: false,
    companionBuffering: false,
    companionEnded: false,
    companionAnchorAt: performance.now()
  };

  if (READ_ONLY) {
    companionBar.classList.add("visible");
    for (var b = 0; b < themeBtns.length; b++) {
      themeBtns[b].addEventListener("click", function() {
        applyTheme(this.getAttribute("data-theme"));
      });
    }
  }

  function applyTheme(nextTheme) {
    var safe = VALID_THEMES[nextTheme] ? nextTheme : "split";
    state.theme = safe;
    stage.classList.remove("theme-split", "theme-full_lyrics", "theme-minimal", "theme-vinyl");
    stage.classList.add("theme-" + safe);
    for (var i = 0; i < themeBtns.length; i++) {
      var btn = themeBtns[i];
      if (btn.getAttribute("data-theme") === safe) btn.classList.add("active");
      else btn.classList.remove("active");
    }
    requestAnimationFrame(function() {
      centerActiveLine(state.activeLineIdx);
    });
  }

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

    if (data.theme && data.themeSeq !== state.themeSeq) {
      state.themeSeq = data.themeSeq || 0;
      applyTheme(data.theme);
    }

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
        vinylArt.src = art;
      } else {
        coverArt.removeAttribute("src");
        bgArt.removeAttribute("src");
        vinylArt.removeAttribute("src");
        coverArt.classList.remove("ready");
        bgArt.classList.remove("ready");
        artFallback.style.display = "flex";
      }
    }

    renderLyrics(state.lines, state.hasSynced);

    if (READ_ONLY) {
      applyCompanionPlayback(data.playback || {
        positionMs: data.positionMs || 0,
        durationMs: data.durationMs || 0,
        isPlaying: Boolean(data.autoplay),
        isBuffering: false,
        hasEnded: false
      });
    } else {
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
  }

  function applyCompanionPlayback(pb) {
    if (!pb) return;
    var now = performance.now();
    var currentExtrapolated = currentCompanionPosMs(now);
    var incomingPos = pb.positionMs || 0;
    if (Math.abs(incomingPos - currentExtrapolated) > 450 || !pb.isPlaying || pb.isBuffering) {
      state.companionPosMs = incomingPos;
    } else {
      state.companionPosMs = currentExtrapolated * 0.65 + incomingPos * 0.35;
    }
    state.companionAnchorAt = now;
    state.companionPlaying = Boolean(pb.isPlaying);
    state.companionBuffering = Boolean(pb.isBuffering);
    state.companionEnded = Boolean(pb.hasEnded);
    if (pb.durationMs && pb.durationMs > 0) {
      state.durationMs = pb.durationMs;
    }
  }

  function currentCompanionPosMs(now) {
    if (!state.companionPlaying || state.companionBuffering || state.companionEnded) {
      return state.companionPosMs;
    }
    var elapsed = Math.max(0, now - state.companionAnchorAt);
    var pos = state.companionPosMs + elapsed;
    return state.durationMs > 0 ? Math.min(pos, state.durationMs) : pos;
  }

  function applyCommand(data) {
    state.cmdSeq = data.cmdSeq;
    if (READ_ONLY) return;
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

  if (!READ_ONLY) {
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
  }

  function pollState() {
    var url = STATE_URL +
      "?gen=" + encodeURIComponent(state.gen) +
      "&cmd=" + encodeURIComponent(state.cmdSeq) +
      "&theme=" + encodeURIComponent(state.themeSeq) +
      (READ_ONLY ? "&readonly=1" : "");
    fetch(url, { cache: "no-store" })
      .then(function(res) { return res.ok ? res.json() : null; })
      .then(function(data) {
        if (!data || data.unchanged) return;
        if (data.gen !== state.gen) {
          applyTrack(data);
        } else {
          if (data.theme && data.themeSeq !== state.themeSeq) {
            state.themeSeq = data.themeSeq || 0;
            applyTheme(data.theme);
          }
          if (READ_ONLY && data.playback) {
            applyCompanionPlayback(data.playback);
          } else if (!READ_ONLY && data.cmdSeq !== state.cmdSeq) {
            applyCommand(data);
          }
        }
      })
      .catch(function() {});
  }

  var lastReportSentAt = 0;
  function sendReport(force) {
    if (READ_ONLY) return;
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
    var durMs;
    var posMs;
    var playing;
    var buffering;
    var ended;

    if (READ_ONLY) {
      durMs = state.durationMs;
      posMs = Math.round(currentCompanionPosMs(performance.now()));
      playing = state.companionPlaying;
      buffering = state.companionBuffering;
      ended = state.companionEnded;
    } else {
      durMs = Number.isFinite(audio.duration) && audio.duration > 0
        ? Math.round(audio.duration * 1000)
        : state.durationMs;
      posMs = Math.round((audio.currentTime || 0) * 1000);
      playing = !audio.paused && !audio.ended;
      buffering = !audio.ended && playing && audio.readyState < 3;
      ended = Boolean(audio.ended);
    }

    if (playing) stage.classList.add("is-playing");
    else stage.classList.remove("is-playing");

    if (ended) statusBadge.textContent = "Ended";
    else if (buffering) statusBadge.textContent = "Buffering";
    else if (playing) statusBadge.textContent = READ_ONLY ? "Synced" : "Live";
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

  applyTheme("split");
  pollState();
  setInterval(pollState, READ_ONLY ? 350 : 240);
  if (!READ_ONLY) {
    setInterval(function() { sendReport(false); }, 450);
  }
  requestAnimationFrame(tick);

  if (!READ_ONLY) {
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
  }
})();
</script>
</body>
</html>
"""
}
