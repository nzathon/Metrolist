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
    --lyric-scale: 1;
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
    transition: opacity 1.2s ease;
  }
  .backdrop.is-dimmed {
    opacity: 0.50;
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
  .bg-canvas { display: none; }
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
    transition: opacity 1.2s ease;
  }
  .stage.is-dimmed {
    opacity: 0.56;
  }
  .stage.no-lyrics.theme-split,
  .stage.no-lyrics.theme-vinyl {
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
  .stage.no-lyrics.theme-split .meta-col,
  .stage.no-lyrics.theme-vinyl .meta-col {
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
  .stage.no-lyrics.theme-split .art-wrap {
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
    background: rgba(255,255,255,0.12);
    box-shadow: 0 0 0 3px rgba(0,0,0,0.45);
  }
  .vinyl-label img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    display: block;
  }
  .vinyl-spindle {
    position: absolute;
    width: 16px;
    height: 16px;
    border-radius: 50%;
    background: #0b0d12;
    border: 2px solid rgba(255,255,255,0.4);
  }
  .track-info {
    display: flex;
    flex-direction: column;
    gap: 0.7vh;
    min-width: 0;
  }
  .title {
    font-size: clamp(22px, 2.5vw, 38px);
    font-weight: 700;
    line-height: 1.15;
    letter-spacing: -0.02em;
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }
  .artist {
    font-size: clamp(16px, 1.5vw, 24px);
    font-weight: 500;
    color: rgba(255,255,255,0.74);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .album {
    font-size: clamp(13px, 1.15vw, 18px);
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
  .stage.no-lyrics.theme-split .lyrics-col,
  .stage.no-lyrics.theme-vinyl .lyrics-col {
    display: none;
  }
  .stage.plain-lyrics .lyrics-col {
    overflow-y: auto;
    -webkit-mask-image: linear-gradient(180deg, transparent 0%, #000 6%, #000 94%, transparent 100%);
    mask-image: linear-gradient(180deg, transparent 0%, #000 6%, #000 94%, transparent 100%);
  }
  .lyrics-track {
    position: relative;
    width: 100%;
    padding: 34vh 0 42vh 0;
    will-change: transform;
    transition: transform 0.62s var(--ease);
  }
  .stage.plain-lyrics .lyrics-track {
    padding: 6vh 0 12vh 0;
    transform: none !important;
  }
  .lyrics-empty {
    display: none;
    height: 100%;
    align-items: center;
    justify-content: center;
    text-align: center;
    font-size: clamp(20px, 2vw, 30px);
    font-weight: 600;
    color: rgba(255,255,255,0.38);
  }
  .stage.no-lyrics .lyrics-empty {
    display: flex;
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
  .stage.plain-lyrics .lyric-line {
    transform: none;
    opacity: 0.88;
    filter: none;
    padding: 1.1vh 0;
  }
  .stage.plain-lyrics .line-main {
    color: rgba(255,255,255,0.9);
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
    font-size: calc(clamp(28px, 3.4vw, 52px) * var(--lyric-scale));
    font-weight: 700;
    line-height: 1.24;
    letter-spacing: -0.02em;
    color: rgba(255, 255, 255, 0.36);
    word-break: normal;
    overflow-wrap: break-word;
    text-wrap: balance;
  }
  .word-group {
    display: inline;
    white-space: nowrap;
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
    font-size: calc(clamp(15px, 1.45vw, 22px) * var(--lyric-scale));
    font-weight: 500;
    line-height: 1.3;
    color: rgba(255, 255, 255, 0.52);
    word-break: normal;
    overflow-wrap: break-word;
    text-wrap: balance;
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
  .stage.theme-full_lyrics {
    grid-template-columns: 1fr;
    grid-template-rows: auto 1fr;
    gap: 2.2vh;
    padding: 4vh 6vw 5vh 6vw;
    align-items: stretch;
  }
  .stage.theme-full_lyrics .meta-col {
    max-width: 100%;
    flex-direction: row;
    align-items: center;
    gap: 18px;
    padding: 12px 18px;
    border-radius: 18px;
    background: rgba(255,255,255,0.07);
    backdrop-filter: blur(18px);
  }
  .stage.theme-full_lyrics .art-wrap {
    width: 56px;
    height: 56px;
    border-radius: 12px;
    box-shadow: 0 8px 20px rgba(0,0,0,0.4);
  }
  .stage.theme-full_lyrics .art-fallback {
    font-size: 24px;
  }
  .stage.theme-full_lyrics .track-info {
    flex: 1;
    gap: 2px;
  }
  .stage.theme-full_lyrics .title {
    font-size: clamp(17px, 1.7vw, 24px);
    -webkit-line-clamp: 1;
  }
  .stage.theme-full_lyrics .artist {
    font-size: clamp(13px, 1.2vw, 17px);
  }
  .stage.theme-full_lyrics .album {
    display: none;
  }
  .stage.theme-full_lyrics .progress-wrap {
    width: min(26vw, 300px);
    flex-shrink: 0;
  }
  .stage.theme-full_lyrics .lyrics-col {
    height: 100%;
  }
  .stage.theme-full_lyrics .lyric-line {
    text-align: center;
    transform-origin: center center;
    padding: 2vh 2vw;
  }
  .stage.theme-full_lyrics .line-main {
    font-size: calc(clamp(32px, 4.3vw, 64px) * var(--lyric-scale));
  }

  /* Theme: MINIMAL */
  .stage.theme-minimal {
    grid-template-columns: 1fr;
    grid-template-rows: auto 1fr;
    gap: 2vh;
    padding: 4.5vh 7vw;
    align-items: stretch;
  }
  .stage.theme-minimal .meta-col {
    max-width: 100%;
    flex-direction: row;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
  }
  .stage.theme-minimal .art-wrap {
    display: none;
  }
  .stage.theme-minimal .track-info {
    gap: 2px;
  }
  .stage.theme-minimal .title {
    font-size: clamp(16px, 1.5vw, 22px);
    color: rgba(255,255,255,0.75);
    -webkit-line-clamp: 1;
  }
  .stage.theme-minimal .artist {
    font-size: clamp(13px, 1.1vw, 16px);
    color: rgba(255,255,255,0.45);
  }
  .stage.theme-minimal .album {
    display: none;
  }
  .stage.theme-minimal .progress-wrap {
    width: min(22vw, 240px);
  }
  .stage.theme-minimal .lyrics-col {
    height: 100%;
  }
  .stage.theme-minimal:not(.plain-lyrics) .lyric-line {
    text-align: center;
    transform-origin: center center;
    opacity: 0;
    filter: blur(2px);
  }
  .stage.theme-minimal.plain-lyrics .lyric-line {
    text-align: center;
  }
  .stage.theme-minimal:not(.plain-lyrics) .lyric-line.near {
    opacity: 0.36;
    filter: blur(0px);
  }
  .stage.theme-minimal:not(.plain-lyrics) .lyric-line.active {
    opacity: 1;
    filter: blur(0px);
  }
  .stage.theme-minimal .line-main {
    font-size: calc(clamp(30px, 4.1vw, 60px) * var(--lyric-scale));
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

  /* Theme: PURE BLACK (OLED true black #000000) */
  body.theme-is-pure-black {
    background: #000000 !important;
  }
  body.theme-is-pure-black .backdrop,
  body.theme-is-pure-black .scrim {
    display: none !important;
  }
  .stage.theme-pure_black.no-lyrics {
    grid-template-columns: 1fr;
    justify-items: center;
    text-align: center;
  }
  .stage.theme-pure_black.no-lyrics .meta-col {
    align-items: center;
    max-width: 560px;
  }
  .stage.theme-pure_black.no-lyrics .art-wrap {
    width: min(34vh, 360px);
  }
  .stage.theme-pure_black.no-lyrics .lyrics-col {
    display: none;
  }
  .stage.theme-pure_black .art-wrap {
    box-shadow: 0 0 0 1px rgba(255,255,255,0.14);
  }
  .stage.theme-pure_black .lyric-line {
    opacity: 0.24;
  }
  .stage.theme-pure_black .lyric-line.past {
    opacity: 0.18;
  }
  .stage.theme-pure_black .lyric-line.near {
    opacity: 0.48;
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

  /* TV Remote OSD feedback pill */
  .osd-toast {
    position: fixed;
    top: 28px;
    left: 50%;
    transform: translate3d(-50%, -12px, 0);
    z-index: 30;
    padding: 10px 20px;
    border-radius: 12px;
    background: rgba(14, 16, 22, 0.86);
    border: 1px solid rgba(255,255,255,0.16);
    backdrop-filter: blur(16px);
    color: #ffffff;
    font-size: 15px;
    font-weight: 600;
    opacity: 0;
    pointer-events: none;
    transition: opacity 0.22s ease, transform 0.22s var(--ease);
  }
  .osd-toast.visible {
    opacity: 1;
    transform: translate3d(-50%, 0, 0);
  }

  .audio-unlock-prompt {
    position: fixed;
    left: 50%;
    bottom: 28px;
    transform: translate3d(-50%, 16px, 0);
    z-index: 35;
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 12px 22px;
    border-radius: 999px;
    border: 1px solid rgba(255,255,255,0.28);
    background: rgba(16, 18, 24, 0.92);
    backdrop-filter: blur(18px);
    color: #ffffff;
    font-size: 15px;
    font-weight: 600;
    cursor: pointer;
    box-shadow: 0 12px 34px rgba(0, 0, 0, 0.45);
    opacity: 0;
    pointer-events: none;
    transition: opacity 0.22s ease, transform 0.22s var(--ease);
  }
  .audio-unlock-prompt.visible {
    opacity: 1;
    pointer-events: auto;
    transform: translate3d(-50%, 0, 0);
  }

  /* Up Next preview pill (bottom-right so it never overlaps top-right progress bar) */
  .up-next-pill {
    position: fixed;
    right: 26px;
    bottom: 24px;
    z-index: 22;
    max-width: min(44vw, 420px);
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 9px 15px;
    border-radius: 14px;
    background: rgba(12, 15, 22, 0.84);
    border: 1px solid rgba(255,255,255,0.16);
    backdrop-filter: blur(18px);
    box-shadow: 0 12px 30px rgba(0, 0, 0, 0.42);
    opacity: 0;
    transform: translate3d(0, 10px, 0);
    pointer-events: none;
    transition: opacity 0.28s ease, transform 0.28s var(--ease);
  }
  .up-next-pill.visible {
    opacity: 1;
    transform: translate3d(0, 0, 0);
  }
  .up-next-label {
    font-size: 11px;
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.08em;
    color: rgba(255,255,255,0.58);
    flex-shrink: 0;
  }
  .up-next-text {
    font-size: 13px;
    font-weight: 600;
    color: #ffffff;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  @media (max-width: 640px) {
    .up-next-pill {
      display: none;
    }
  }

  /* Paused companion QR card (bottom-left on TV) */
  .paused-qr-card {
    position: fixed;
    left: 26px;
    bottom: 24px;
    z-index: 22;
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 10px 14px 10px 10px;
    border-radius: 16px;
    background: rgba(12, 15, 22, 0.86);
    border: 1px solid rgba(255,255,255,0.16);
    backdrop-filter: blur(18px);
    box-shadow: 0 14px 36px rgba(0, 0, 0, 0.48);
    opacity: 0;
    transform: translate3d(0, 12px, 0) scale(0.96);
    pointer-events: none;
    transition: opacity 0.28s ease, transform 0.28s var(--ease);
  }
  .paused-qr-card.visible {
    opacity: 1;
    transform: translate3d(0, 0, 0) scale(1);
  }
  .paused-qr-img {
    width: 84px;
    height: 84px;
    border-radius: 10px;
    background: #ffffff;
    display: block;
    flex-shrink: 0;
  }
  .paused-qr-meta {
    display: flex;
    flex-direction: column;
    gap: 3px;
    max-width: 170px;
  }
  .paused-qr-title {
    font-size: 13px;
    font-weight: 700;
    color: #ffffff;
    letter-spacing: -0.01em;
  }
  .paused-qr-sub {
    font-size: 11px;
    line-height: 1.3;
    color: rgba(255,255,255,0.68);
  }
  @media (max-width: 640px) {
    .paused-qr-card {
      display: none;
    }
  }

  /* Android TV WebView GPU-safe mode: prevent compositor thrashing, flicker, and freezes */
  body.tv-webview .bg-art {
    display: none !important;
    animation: none !important;
  }
  body.tv-webview .bg-canvas {
    display: block;
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    object-fit: cover;
    opacity: 0;
    transition: opacity 0.65s ease;
  }
  body.tv-webview .bg-canvas.ready {
    opacity: 1;
  }
  body.tv-webview .backdrop,
  body.tv-webview .stage {
    transition: opacity 0.85s ease !important;
  }
  body.tv-webview .scrim {
    transition: background 0.5s ease !important;
  }
  body.tv-webview .art-wrap {
    box-shadow: 0 12px 28px rgba(0, 0, 0, 0.55);
    transition: transform 0.65s var(--ease), opacity 0.5s ease;
  }
  body.tv-webview .vinyl-disc {
    box-shadow: 0 12px 28px rgba(0, 0, 0, 0.58);
  }
  body.tv-webview .lyrics-col {
    -webkit-mask-image: none !important;
    mask-image: none !important;
  }
  body.tv-webview .lyrics-track {
    transition: transform 0.58s var(--ease);
  }
  body.tv-webview .lyric-line {
    filter: none !important;
    transition: transform 0.50s var(--ease), opacity 0.44s ease !important;
  }
  body.tv-webview .lyric-line.past,
  body.tv-webview .lyric-line.near,
  body.tv-webview .lyric-line.active,
  body.tv-webview .stage.theme-minimal:not(.plain-lyrics) .lyric-line,
  body.tv-webview .stage.theme-minimal:not(.plain-lyrics) .lyric-line.near,
  body.tv-webview .stage.theme-minimal:not(.plain-lyrics) .lyric-line.active {
    filter: none !important;
  }
  body.tv-webview .lyric-line.active .line-main.plain-line {
    text-shadow: none;
  }
  body.tv-webview .word {
    display: inline-block;
    position: relative;
    vertical-align: baseline;
    --rp: 100%;
    background-image: none !important;
    -webkit-background-clip: border-box !important;
    background-clip: border-box !important;
    -webkit-text-fill-color: currentColor !important;
    color: rgba(255, 255, 255, 0.36);
    will-change: auto;
    transition: transform 0.24s var(--ease);
  }
  body.tv-webview .word::after {
    content: attr(data-t);
    position: absolute;
    inset: 0;
    color: #ffffff;
    pointer-events: none;
    display: none;
  }
  body.tv-webview .lyric-line.active .word.word-active::after {
    display: block;
    -webkit-clip-path: inset(-2px var(--rp, 100%) -4px 0);
    clip-path: inset(-2px var(--rp, 100%) -4px 0);
  }
  body.tv-webview .lyric-line.past .word,
  body.tv-webview .lyric-line.active .word.word-done {
    color: #ffffff;
    --rp: 0%;
  }
  body.tv-webview .lyric-line.active .word.word-active {
    transform: translate3d(0, -2px, 0) scale(1.03);
    filter: none !important;
  }
  body.tv-webview .stage.theme-full_lyrics .meta-col,
  body.tv-webview .companion-bar,
  body.tv-webview .osd-toast,
  body.tv-webview .audio-unlock-prompt,
  body.tv-webview .up-next-pill,
  body.tv-webview .paused-qr-card {
    -webkit-backdrop-filter: none !important;
    backdrop-filter: none !important;
    background: rgba(12, 15, 22, 0.94);
    box-shadow: 0 8px 20px rgba(0, 0, 0, 0.45);
  }

  @media (max-width: 820px) {
    .stage:not(.no-lyrics),
    .stage.theme-full_lyrics,
    .stage.theme-minimal {
      grid-template-columns: 1fr;
      grid-template-rows: auto 1fr;
      gap: 16px;
      padding: 20px 20px 72px 20px;
      align-items: stretch;
    }
    .stage:not(.no-lyrics) .meta-col,
    .stage.theme-full_lyrics .meta-col,
    .stage.theme-minimal .meta-col {
      max-width: 100%;
      flex-direction: row;
      flex-wrap: wrap;
      align-items: center;
      gap: 12px;
    }
    .stage:not(.no-lyrics) .art-wrap,
    .stage.theme-full_lyrics .art-wrap {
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
    .stage:not(.no-lyrics) .track-info,
    .stage.theme-full_lyrics .track-info,
    .stage.theme-minimal .track-info {
      flex: 1;
      min-width: 160px;
    }
    .stage:not(.no-lyrics) .title,
    .stage.theme-full_lyrics .title,
    .stage.theme-minimal .title {
      font-size: 18px;
      -webkit-line-clamp: 1;
    }
    .stage:not(.no-lyrics) .artist,
    .stage.theme-full_lyrics .artist,
    .stage.theme-minimal .artist {
      font-size: 14px;
    }
    .stage:not(.no-lyrics) .album,
    .stage.theme-full_lyrics .album,
    .stage.theme-minimal .album {
      display: none;
    }
    .stage:not(.no-lyrics) .progress-wrap,
    .stage.theme-full_lyrics .progress-wrap,
    .stage.theme-minimal .progress-wrap {
      width: 100%;
    }
    .stage:not(.no-lyrics) .lyrics-col,
    .stage.theme-full_lyrics .lyrics-col,
    .stage.theme-minimal .lyrics-col {
      height: 100%;
    }
    .line-main {
      font-size: calc(clamp(22px, 6vw, 32px) * var(--lyric-scale)) !important;
    }
    .sub {
      font-size: calc(14px * var(--lyric-scale)) !important;
    }
  }
</style>
</head>
<body>
  <div id="backdropEl" class="backdrop">
    <img id="bgArt" class="bg-art" alt="">
    <canvas id="bgCanvas" class="bg-canvas" width="96" height="96"></canvas>
  </div>
  <div class="scrim"></div>
  <div id="osdToast" class="osd-toast"></div>
  <div id="upNextPill" class="up-next-pill">
    <span class="up-next-label">Up next</span>
    <span id="upNextText" class="up-next-text"></span>
  </div>
  <button id="audioUnlockPrompt" class="audio-unlock-prompt" type="button">&#9654; Tap or press OK to start audio</button>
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
      <div id="lyricsEmpty" class="lyrics-empty">No lyrics available</div>
      <div id="lyricsTrack" class="lyrics-track"></div>
    </section>
  </main>

  <div id="pausedQrCard" class="paused-qr-card">
    <img id="pausedQrImg" class="paused-qr-img" alt="QR Code">
    <div class="paused-qr-meta">
      <div class="paused-qr-title">Scan for lyrics</div>
      <div class="paused-qr-sub">Follow live lyrics on your phone</div>
    </div>
  </div>

  <div id="companionBar" class="companion-bar">
    <button class="theme-btn" data-theme="split">Split</button>
    <button class="theme-btn" data-theme="full_lyrics">Full</button>
    <button class="theme-btn" data-theme="minimal">Minimal</button>
    <button class="theme-btn" data-theme="vinyl">Vinyl</button>
    <button class="theme-btn" data-theme="pure_black">Black</button>
  </div>

  <audio id="audio" preload="auto"></audio>

<script>
(function() {
  var TOKEN = "__RECEIVER_TOKEN__";
  var READ_ONLY = /[?&](readonly=1|mode=view)\b/.test(window.location.search || "");
  var IS_TV_WEBVIEW = /MetrolistTvReceiver/i.test(navigator.userAgent || "");
  if (IS_TV_WEBVIEW && document.body) {
    document.body.classList.add("tv-webview");
  }
  var STATE_URL = "/receiver/" + TOKEN + "/state";
  var REPORT_URL = "/receiver/" + TOKEN + "/report";
  var CONTROL_URL = "/receiver/" + TOKEN + "/control";

  var audio = document.getElementById("audio");
  var backdropEl = document.getElementById("backdropEl");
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
  var osdToast = document.getElementById("osdToast");
  var audioUnlockPrompt = document.getElementById("audioUnlockPrompt");
  var upNextPill = document.getElementById("upNextPill");
  var upNextText = document.getElementById("upNextText");
  var pausedQrCard = document.getElementById("pausedQrCard");
  var pausedQrImg = document.getElementById("pausedQrImg");
  if (!READ_ONLY && pausedQrImg) {
    pausedQrImg.src = "/receiver/" + TOKEN + "/qr.svg";
  }

  var VALID_THEMES = { split: true, full_lyrics: true, minimal: true, vinyl: true, pure_black: true };

  var FONT_SCALE_FACTORS = { small: 0.84, normal: 1, large: 1.22, extra_large: 1.46 };

  var state = {
    gen: -1,
    mediaGen: -1,
    cmdSeq: 0,
    themeSeq: -1,
    lyricsSeq: -1,
    volumeSeq: -1,
    volume: 1,
    theme: "split",
    fontScale: "normal",
    upNextTitle: "",
    upNextArtist: "",
    pausedSinceAt: null,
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
    audioRetries: 0,
    lastAudioPosSec: 0,
    companionPosMs: 0,
    companionPlaying: false,
    companionBuffering: false,
    companionEnded: false,
    companionAnchorAt: performance.now()
  };

  function setAudioUnlockVisible(visible) {
    if (!audioUnlockPrompt || READ_ONLY) return;
    if (visible) audioUnlockPrompt.classList.add("visible");
    else audioUnlockPrompt.classList.remove("visible");
  }

  function tryBrowserAudioPlay() {
    if (READ_ONLY) return;
    try {
      var p = audio.play();
      if (p && typeof p.then === "function") {
        p.then(function() {
          setAudioUnlockVisible(false);
        }).catch(function(err) {
          if (err && (err.name === "NotAllowedError" || err.name === "AbortError") && state.desiredPlaying && audio.paused) {
            setAudioUnlockVisible(true);
          }
        });
      } else {
        setAudioUnlockVisible(false);
      }
    } catch (e) {}
  }

  if (audioUnlockPrompt && !READ_ONLY) {
    audioUnlockPrompt.addEventListener("click", function() {
      state.desiredPlaying = true;
      tryBrowserAudioPlay();
      sendReport(true);
    });
  }

  var osdTimer = null;
  function showOsd(label) {
    if (!osdToast || !label) return;
    osdToast.textContent = label;
    osdToast.classList.add("visible");
    if (osdTimer) clearTimeout(osdTimer);
    osdTimer = setTimeout(function() {
      osdToast.classList.remove("visible");
    }, 1500);
  }

  if (READ_ONLY) {
    companionBar.classList.add("visible");
    for (var b = 0; b < themeBtns.length; b++) {
      themeBtns[b].addEventListener("click", function() {
        applyTheme(this.getAttribute("data-theme"));
      });
    }
  }

  var bgCanvas = document.getElementById("bgCanvas");
  var bgScratchCanvas = null;
  var domCache = {
    playing: null,
    badge: "",
    pausedQr: null,
    upNext: null,
    dimmed: false,
    timeCur: "",
    timeTotal: "",
    progress: ""
  };

  function setStatusBadge(text) {
    if (text !== domCache.badge) {
      domCache.badge = text;
      statusBadge.textContent = text;
    }
  }

  function drawTvBackdropCanvas(img) {
    if (!IS_TV_WEBVIEW || !bgCanvas || !img) return;
    try {
      if (!bgScratchCanvas) {
        bgScratchCanvas = document.createElement("canvas");
        bgScratchCanvas.width = 18;
        bgScratchCanvas.height = 18;
      }
      var sctx = bgScratchCanvas.getContext("2d");
      var bctx = bgCanvas.getContext("2d");
      if (!sctx || !bctx) return;
      sctx.clearRect(0, 0, 18, 18);
      sctx.drawImage(img, 0, 0, 18, 18);
      bctx.fillStyle = "#08090d";
      bctx.fillRect(0, 0, bgCanvas.width, bgCanvas.height);
      bctx.save();
      bctx.globalAlpha = 0.52;
      bctx.imageSmoothingEnabled = true;
      bctx.drawImage(bgScratchCanvas, 0, 0, bgCanvas.width, bgCanvas.height);
      bctx.restore();
      bctx.fillStyle = "rgba(8, 9, 13, 0.34)";
      bctx.fillRect(0, 0, bgCanvas.width, bgCanvas.height);
      bgCanvas.classList.add("ready");
    } catch (e) {}
  }

  function clearTvBackdropCanvas() {
    if (!bgCanvas) return;
    bgCanvas.classList.remove("ready");
    try {
      var bctx = bgCanvas.getContext("2d");
      if (bctx) bctx.clearRect(0, 0, bgCanvas.width, bgCanvas.height);
    } catch (e) {}
  }

  function resetDimTimer() {
    state.pausedSinceAt = null;
    if (domCache.dimmed) {
      domCache.dimmed = false;
      if (stage) stage.classList.remove("is-dimmed");
      if (backdropEl) backdropEl.classList.remove("is-dimmed");
    }
  }

  function applyFontScale(nextScale) {
    var safe = FONT_SCALE_FACTORS[nextScale] ? nextScale : "normal";
    state.fontScale = safe;
    document.documentElement.style.setProperty("--lyric-scale", String(FONT_SCALE_FACTORS[safe]));
    if (state.hasSynced && state.activeLineIdx >= 0) {
      requestAnimationFrame(function() {
        centerActiveLine(state.activeLineIdx);
      });
    }
  }

  function applyVolume(vol, showToast) {
    if (READ_ONLY || typeof vol !== "number" || !Number.isFinite(vol)) return;
    var clamped = Math.min(1, Math.max(0, vol));
    state.volume = clamped;
    audio.volume = clamped;
    audio.muted = clamped <= 0.001;
    if (showToast) {
      showOsd("Volume " + Math.round(clamped * 100) + "%");
    }
  }

  function updateUpNextMeta(data) {
    state.upNextTitle = (data && data.upNextTitle) ? String(data.upNextTitle) : "";
    state.upNextArtist = (data && data.upNextArtist) ? String(data.upNextArtist) : "";
    if (upNextText) {
      upNextText.textContent = state.upNextArtist ? (state.upNextTitle + " \u00b7 " + state.upNextArtist) : state.upNextTitle;
    }
  }

  function applyTheme(nextTheme) {
    var safe = VALID_THEMES[nextTheme] ? nextTheme : "split";
    state.theme = safe;
    stage.classList.remove("theme-split", "theme-full_lyrics", "theme-minimal", "theme-vinyl", "theme-pure_black");
    stage.classList.add("theme-" + safe);
    if (document.body) {
      document.body.classList.toggle("theme-is-pure-black", safe === "pure_black");
    }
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
    if (IS_TV_WEBVIEW) {
      drawTvBackdropCanvas(coverArt);
    }
  });
  coverArt.addEventListener("error", function() {
    coverArt.classList.remove("ready");
    artFallback.style.display = "flex";
    if (IS_TV_WEBVIEW) {
      clearTvBackdropCanvas();
    }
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
    lyricsViewport.scrollTop = 0;

    if (!lines || lines.length === 0) {
      stage.classList.remove("plain-lyrics");
      stage.classList.add("no-lyrics");
      return;
    }
    stage.classList.remove("no-lyrics");
    if (hasSynced) {
      stage.classList.remove("plain-lyrics");
    } else {
      stage.classList.add("plain-lyrics");
    }

    var frag = document.createDocumentFragment();
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i];
      var row = document.createElement("div");
      row.className = "lyric-line" + (line.isBackground ? " bg-line" : "");

      var main = document.createElement("div");
      var hasWords = hasSynced && line.words && line.words.length > 0;
      main.className = "line-main" + (hasWords ? "" : " plain-line");

      var wordsForLine = [];
      if (hasWords) {
        var cjkRe = /[\u3040-\u30FF\u3400-\u9FFF\uAC00-\uD7AF]/;
        var currentGroup = null;
        var currentGroupChars = 0;
        for (var w = 0; w < line.words.length; w++) {
          var wordObj = line.words[w];
          var wordText = wordObj.text || "";
          var isCjk = cjkRe.test(wordText);
          if (isCjk) {
            currentGroup = null;
            currentGroupChars = 0;
          }
          var span = document.createElement("span");
          span.className = "word";
          span.textContent = wordText;
          if (IS_TV_WEBVIEW) {
            span.setAttribute("data-t", wordText);
          }
          if (isCjk) {
            main.appendChild(span);
          } else {
            if (!currentGroup || currentGroupChars >= 28) {
              currentGroup = document.createElement("span");
              currentGroup.className = "word-group";
              currentGroupChars = 0;
              main.appendChild(currentGroup);
            }
            currentGroup.appendChild(span);
            currentGroupChars += wordText.length;
          }
          if (wordObj.hasTrailingSpace && w < line.words.length - 1) {
            main.appendChild(document.createTextNode(" "));
            currentGroup = null;
            currentGroupChars = 0;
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

  function updateMediaSessionMetadata(title, artist, album, artUrl) {
    if (READ_ONLY || !("mediaSession" in navigator)) return;
    try {
      var artworkList = artUrl ? [{ src: artUrl, sizes: "512x512" }] : [];
      navigator.mediaSession.metadata = new MediaMetadata({
        title: title || "Metrolist",
        artist: artist || "",
        album: album || "",
        artwork: artworkList
      });
    } catch (e) {}
  }

  function applyTrack(data) {
    state.gen = data.gen;
    state.mediaGen = data.mediaGeneration;
    state.cmdSeq = data.cmdSeq || 0;
    state.lyricsSeq = data.lyricsSeq || 0;
    state.durationMs = data.durationMs || 0;
    state.offsetMs = (data.lyrics && data.lyrics.offsetMs) || 0;
    state.hasSynced = Boolean(data.lyrics && data.lyrics.hasSyncedLyrics);
    state.lines = (data.lyrics && data.lyrics.lines) || [];
    state.desiredPlaying = Boolean(data.autoplay);
    state.audioRetries = 0;
    state.lastAudioPosSec = (data.positionMs || 0) / 1000;

    resetDimTimer();
    if (data.themeSeq !== undefined && data.themeSeq !== state.themeSeq) {
      state.themeSeq = data.themeSeq || 0;
      if (data.theme) applyTheme(data.theme);
      if (data.fontScale) applyFontScale(data.fontScale);
    } else {
      if (data.theme) applyTheme(data.theme);
      if (data.fontScale) applyFontScale(data.fontScale);
    }
    updateUpNextMeta(data);
    if (!READ_ONLY && data.volumeSeq !== undefined) {
      state.volumeSeq = data.volumeSeq;
      if (typeof data.volume === "number") applyVolume(data.volume, false);
    }

    var trackTitle = data.title || "Metrolist";
    var trackArtist = data.artist || "";
    var trackAlbum = data.album || "";
    titleEl.textContent = trackTitle;
    artistEl.textContent = trackArtist;
    albumEl.textContent = trackAlbum;
    var totalFormatted = formatMs(state.durationMs);
    domCache.timeTotal = totalFormatted;
    timeTotalEl.textContent = totalFormatted;

    var art = data.artworkUrl || "";
    if (art !== state.lastArtwork) {
      state.lastArtwork = art;
      if (art) {
        coverArt.classList.remove("ready");
        coverArt.src = art;
        vinylArt.src = art;
        if (IS_TV_WEBVIEW) {
          clearTvBackdropCanvas();
        } else {
          bgArt.classList.remove("ready");
          bgArt.src = art;
        }
      } else {
        coverArt.removeAttribute("src");
        bgArt.removeAttribute("src");
        vinylArt.removeAttribute("src");
        coverArt.classList.remove("ready");
        bgArt.classList.remove("ready");
        clearTvBackdropCanvas();
        artFallback.style.display = "flex";
      }
    }

    updateMediaSessionMetadata(trackTitle, trackArtist, trackAlbum, art);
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
          tryBrowserAudioPlay();
        }
      }
      sendReport(true);
    }
    wakeTick();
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
    wakeTick();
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
      tryBrowserAudioPlay();
    } else if (cmd === "PAUSE") {
      state.desiredPlaying = false;
      audio.pause();
    } else if (cmd === "SEEK") {
      var targetSec = Math.max(0, (data.seekPositionMs || 0) / 1000);
      state.lastAudioPosSec = targetSec;
      if (audio.readyState >= 1) {
        audio.currentTime = targetSec;
      } else {
        state.pendingSeekSec = targetSec;
      }
    }
    sendReport(true);
    wakeTick();
  }

  function sendRemoteControl(action, positionMs, osdLabel) {
    if (READ_ONLY) return;
    if (osdLabel) showOsd(osdLabel);
    if (action === "PLAY") {
      state.desiredPlaying = true;
      tryBrowserAudioPlay();
      sendReport(true);
    } else if (action === "PAUSE") {
      state.desiredPlaying = false;
      audio.pause();
      sendReport(true);
    } else if (action === "TOGGLE_PLAY_PAUSE") {
      if (audio.paused) {
        state.desiredPlaying = true;
        tryBrowserAudioPlay();
        showOsd("Playing");
      } else {
        state.desiredPlaying = false;
        audio.pause();
        showOsd("Paused");
      }
      sendReport(true);
    }
    fetch(CONTROL_URL, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        action: action,
        positionMs: Math.round(positionMs || 0)
      }),
      keepalive: true
    }).catch(function() {});
  }

  if (!READ_ONLY) {
    if ("mediaSession" in navigator) {
      try {
        navigator.mediaSession.setActionHandler("play", function() {
          sendRemoteControl("PLAY", 0, "Playing");
        });
        navigator.mediaSession.setActionHandler("pause", function() {
          sendRemoteControl("PAUSE", 0, "Paused");
        });
        navigator.mediaSession.setActionHandler("nexttrack", function() {
          sendRemoteControl("NEXT", 0, "Next Track");
        });
        navigator.mediaSession.setActionHandler("previoustrack", function() {
          sendRemoteControl("PREVIOUS", 0, "Previous Track");
        });
        navigator.mediaSession.setActionHandler("seekforward", function(details) {
          var delta = ((details && details.seekOffset) || 10) * 1000;
          sendRemoteControl("SEEK_BY", delta, "+10s");
        });
        navigator.mediaSession.setActionHandler("seekbackward", function(details) {
          var delta = -(((details && details.seekOffset) || 10) * 1000);
          sendRemoteControl("SEEK_BY", delta, "-10s");
        });
        navigator.mediaSession.setActionHandler("seekto", function(details) {
          if (details && typeof details.seekTime === "number") {
            sendRemoteControl("SEEK_TO", Math.max(0, details.seekTime * 1000));
          }
        });
      } catch (e) {}
    }

    var lastKeyActionAt = 0;
    window.addEventListener("keydown", function(e) {
      var now = Date.now();
      if (now - lastKeyActionAt < 220) return;
      var k = e.key || "";
      var code = e.keyCode || e.which || 0;
      if (k === "MediaPlayPause" || k === " " || k === "Enter" || k === "Select" || code === 179 || code === 85 || code === 32 || code === 13) {
        lastKeyActionAt = now;
        e.preventDefault();
        sendRemoteControl("TOGGLE_PLAY_PAUSE", 0);
      } else if (k === "MediaPlay" || code === 126) {
        lastKeyActionAt = now;
        e.preventDefault();
        sendRemoteControl("PLAY", 0, "Playing");
      } else if (k === "MediaPause" || code === 127) {
        lastKeyActionAt = now;
        e.preventDefault();
        sendRemoteControl("PAUSE", 0, "Paused");
      } else if (k === "ArrowRight" || code === 39) {
        lastKeyActionAt = now;
        e.preventDefault();
        sendRemoteControl("SEEK_BY", 5000, "+5s");
      } else if (k === "ArrowLeft" || code === 37) {
        lastKeyActionAt = now;
        e.preventDefault();
        sendRemoteControl("SEEK_BY", -5000, "-5s");
      } else if (k === "MediaTrackNext" || k === "ChannelUp" || code === 176 || code === 87 || code === 166 || code === 427) {
        lastKeyActionAt = now;
        e.preventDefault();
        sendRemoteControl("NEXT", 0, "Next Track");
      } else if (k === "MediaTrackPrevious" || k === "ChannelDown" || code === 177 || code === 88 || code === 167 || code === 428) {
        lastKeyActionAt = now;
        e.preventDefault();
        sendRemoteControl("PREVIOUS", 0, "Previous Track");
      } else if (k === "MediaFastForward" || code === 228 || code === 90) {
        lastKeyActionAt = now;
        e.preventDefault();
        sendRemoteControl("SEEK_BY", 10000, "+10s");
      } else if (k === "MediaRewind" || code === 227 || code === 89) {
        lastKeyActionAt = now;
        e.preventDefault();
        sendRemoteControl("SEEK_BY", -10000, "-10s");
      }
    });

    audio.addEventListener("loadedmetadata", function() {
      state.audioRetries = 0;
      if (state.pendingSeekSec !== null) {
        try {
          audio.currentTime = state.pendingSeekSec;
        } catch (e) {}
        state.pendingSeekSec = null;
      }
      if (state.desiredPlaying && audio.paused) {
        tryBrowserAudioPlay();
      }
      sendReport(true);
    });

    audio.addEventListener("canplay", function() {
      state.audioRetries = 0;
      if (state.desiredPlaying && audio.paused && !audio.ended) {
        tryBrowserAudioPlay();
      }
      sendReport(true);
    });

    audio.addEventListener("timeupdate", function() {
      if (Number.isFinite(audio.currentTime) && audio.currentTime > 0) {
        state.lastAudioPosSec = audio.currentTime;
      }
    });

    audio.addEventListener("error", function() {
      if (audio.src && state.audioRetries < 3) {
        state.audioRetries += 1;
        var retryDelay = state.audioRetries * 1300;
        var resumeSec = state.lastAudioPosSec || 0;
        var expectedMediaGen = state.mediaGen;
        setTimeout(function() {
          if (state.mediaGen !== expectedMediaGen) return;
          state.pendingSeekSec = resumeSec > 0.4 ? resumeSec : null;
          audio.load();
          if (state.desiredPlaying) {
            tryBrowserAudioPlay();
          }
        }, retryDelay);
        return;
      }
      sendReport(true);
    });

    ["play", "pause", "playing", "waiting", "seeking", "seeked", "ended"].forEach(function(evt) {
      audio.addEventListener(evt, function() {
        if (evt === "play" || evt === "playing") setAudioUnlockVisible(false);
        sendReport(true);
        wakeTick();
      });
    });
  }

  var pollInFlight = false;
  var consecutivePollFailures = 0;
  function handleDisconnectedPoll(immediate) {
    consecutivePollFailures++;
    if (!READ_ONLY && state.gen > 0 && (immediate || consecutivePollFailures >= 2)) {
      state.desiredPlaying = false;
      if (!audio.paused) audio.pause();
      if (immediate && audio.hasAttribute("src")) {
        audio.removeAttribute("src");
        audio.load();
      }
      setStatusBadge("Disconnected");
      wakeTick();
    } else if (READ_ONLY && state.gen > 0 && (immediate || consecutivePollFailures >= 3)) {
      state.companionPlaying = false;
      setStatusBadge("Disconnected");
      wakeTick();
    }
  }
  function pollState() {
    if (pollInFlight) return;
    pollInFlight = true;
    var ctrl = typeof AbortController !== "undefined" ? new AbortController() : null;
    var timer = ctrl ? setTimeout(function() { ctrl.abort(); }, 3500) : null;
    var url = STATE_URL +
      "?gen=" + encodeURIComponent(state.gen) +
      "&cmd=" + encodeURIComponent(state.cmdSeq) +
      "&theme=" + encodeURIComponent(state.themeSeq) +
      "&lyrics=" + encodeURIComponent(state.lyricsSeq) +
      "&vol=" + encodeURIComponent(state.volumeSeq) +
      (READ_ONLY ? "&readonly=1" : "");
    var opts = { cache: "no-store" };
    if (ctrl) opts.signal = ctrl.signal;
    fetch(url, opts)
      .then(function(res) {
        if (!res.ok) {
          handleDisconnectedPoll(res.status === 404);
          return null;
        }
        consecutivePollFailures = 0;
        return res.json();
      })
      .then(function(data) {
        if (!data || data.unchanged) return;
        if (data.gen !== state.gen) {
          applyTrack(data);
        } else {
          if (data.themeSeq !== undefined && data.themeSeq !== state.themeSeq) {
            state.themeSeq = data.themeSeq || 0;
            if (data.theme) applyTheme(data.theme);
            if (data.fontScale) applyFontScale(data.fontScale);
            updateUpNextMeta(data);
          }
          if (!READ_ONLY && data.volumeSeq !== undefined && data.volumeSeq !== state.volumeSeq) {
            var hadVolume = state.volumeSeq >= 0;
            state.volumeSeq = data.volumeSeq;
            if (typeof data.volume === "number") {
              applyVolume(data.volume, hadVolume);
            }
          }
          if (data.lyrics && data.lyricsSeq !== undefined && data.lyricsSeq !== state.lyricsSeq) {
            state.lyricsSeq = data.lyricsSeq;
            state.offsetMs = data.lyrics.offsetMs || 0;
            state.hasSynced = Boolean(data.lyrics.hasSyncedLyrics);
            state.lines = data.lyrics.lines || [];
            renderLyrics(state.lines, state.hasSynced);
          }
          if (READ_ONLY && data.playback) {
            applyCompanionPlayback(data.playback);
          } else if (!READ_ONLY && data.cmdSeq !== state.cmdSeq) {
            applyCommand(data);
          }
        }
      })
      .catch(function() {
        handleDisconnectedPoll(false);
      })
      .then(function() {
        if (timer) clearTimeout(timer);
        pollInFlight = false;
      });
  }

  var lastReportSentAt = 0;
  function sendReport(force) {
    if (READ_ONLY) return;
    var now = Date.now();
    if (!force && now - lastReportSentAt < 900) return;
    if (state.mediaGen < 0) return;
    lastReportSentAt = now;
    var durMs = Number.isFinite(audio.duration) && audio.duration > 0
      ? Math.round(audio.duration * 1000)
      : state.durationMs;
    var posMs = Math.round((audio.currentTime || 0) * 1000);
    var playing = !audio.paused && !audio.ended;
    var buffering = !audio.ended && playing && audio.readyState < 3;
    var fatalError = (audio.error && state.audioRetries >= 3) ? String(audio.error.code || "MEDIA_ERROR") : null;
    var payload = {
      mediaGeneration: state.mediaGen,
      positionMs: posMs,
      durationMs: durMs,
      isPlaying: playing,
      isBuffering: buffering,
      hasEnded: Boolean(audio.ended),
      error: fatalError
    };
    if ("mediaSession" in navigator) {
      try {
        navigator.mediaSession.playbackState = playing ? "playing" : "paused";
        if (navigator.mediaSession.setPositionState && durMs > 0) {
          navigator.mediaSession.setPositionState({
            duration: durMs / 1000,
            playbackRate: 1,
            position: Math.min(durMs / 1000, Math.max(0, posMs / 1000))
          });
        }
      } catch (e) {}
    }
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
    if (!state.hasSynced) {
      lyricsTrack.style.transform = "translate3d(0, 0px, 0)";
      return;
    }
    if (idx < 0 || idx >= state.lineNodes.length) {
      lyricsTrack.style.transform = "translate3d(0, 0px, 0)";
      return;
    }
    var node = state.lineNodes[idx];
    var vpH = lyricsViewport.clientHeight || 600;
    var targetY = -(node.offsetTop - vpH * 0.36 + node.offsetHeight * 0.5);
    lyricsTrack.style.transform = "translate3d(0, " + Math.round(targetY) + "px, 0)";
  }

  var tickRafId = 0;
  var tickTimeoutId = 0;
  function scheduleNextTick(activeMotion) {
    if (tickRafId || tickTimeoutId) return;
    if (activeMotion) {
      tickRafId = requestAnimationFrame(tick);
    } else {
      tickTimeoutId = setTimeout(tick, 250);
    }
  }
  function wakeTick() {
    if (tickRafId) return;
    if (tickTimeoutId) {
      clearTimeout(tickTimeoutId);
      tickTimeoutId = 0;
    }
    tickRafId = requestAnimationFrame(tick);
  }

  function tick() {
    tickRafId = 0;
    tickTimeoutId = 0;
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

    if (playing !== domCache.playing) {
      domCache.playing = playing;
      if (playing) stage.classList.add("is-playing");
      else stage.classList.remove("is-playing");
    }

    var nextBadge = ended
      ? "Ended"
      : (buffering
        ? "Buffering"
        : (playing
          ? (READ_ONLY ? "Synced" : "Live")
          : ((consecutivePollFailures >= 2 && state.gen > 0) ? "Disconnected" : "Paused")));
    setStatusBadge(nextBadge);

    if (pausedQrCard) {
      var showPausedQr = !READ_ONLY && state.gen > 0 && !playing && !buffering && (!state.desiredPlaying || ended);
      if (showPausedQr !== domCache.pausedQr) {
        domCache.pausedQr = showPausedQr;
        pausedQrCard.classList.toggle("visible", showPausedQr);
      }
    }

    if (upNextPill) {
      var remainingMs = durMs > 0 ? (durMs - posMs) : 0;
      var showUpNext = !READ_ONLY && state.gen > 0 && Boolean(state.upNextTitle) && durMs > 20000 && remainingMs <= 12000 && remainingMs > 400 && !ended;
      if (showUpNext !== domCache.upNext) {
        domCache.upNext = showUpNext;
        upNextPill.classList.toggle("visible", showUpNext);
      }
    }

    if (!READ_ONLY && state.gen > 0 && !playing && !buffering) {
      var nowDim = performance.now();
      if (state.pausedSinceAt === null) {
        state.pausedSinceAt = nowDim;
      } else if (!domCache.dimmed && nowDim - state.pausedSinceAt >= 20000) {
        domCache.dimmed = true;
        stage.classList.add("is-dimmed");
        if (backdropEl) backdropEl.classList.add("is-dimmed");
      }
    } else {
      resetDimTimer();
    }

    var curFormatted = formatMs(posMs);
    if (curFormatted !== domCache.timeCur) {
      domCache.timeCur = curFormatted;
      timeCurrentEl.textContent = curFormatted;
    }
    if (durMs > 0) {
      var totalFmt = formatMs(durMs);
      if (totalFmt !== domCache.timeTotal) {
        domCache.timeTotal = totalFmt;
        timeTotalEl.textContent = totalFmt;
      }
      var rawProgress = Math.min(100, Math.max(0, (posMs / durMs) * 100));
      var nextProgress = rawProgress.toFixed(2) + "%";
      if (nextProgress !== domCache.progress) {
        domCache.progress = nextProgress;
        progressFill.style.width = nextProgress;
      }
    } else if (domCache.progress !== "0%") {
      domCache.progress = "0%";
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
          if (node.className !== cls) {
            node.className = cls;
          }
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
          var pct = rawP <= 0 ? 0 : (rawP >= 1 ? 100 : Math.round(rawP * 100));
          if (pct !== wd.lastP) {
            wd.lastP = pct;
            if (IS_TV_WEBVIEW) {
              wd.el.style.setProperty("--rp", (100 - pct) + "%");
            } else {
              wd.el.style.setProperty("--p", pct + "%");
            }
          }
          var nextState = rawP >= 1 ? 2 : (rawP > 0 ? 1 : 0);
          if (nextState !== wd.state) {
            wd.state = nextState;
            wd.el.className = nextState === 1 ? "word word-active" : (nextState === 2 ? "word word-done" : "word");
          }
        }
      }
    }

    scheduleNextTick(playing || buffering);
  }

  function onUserActivity() {
    resetDimTimer();
    wakeTick();
  }
  document.addEventListener("keydown", onUserActivity);
  document.addEventListener("pointerdown", onUserActivity);
  applyTheme("split");
  applyFontScale("normal");
  function nextPollIntervalMs() {
    if (READ_ONLY) {
      return state.companionPlaying ? 850 : 1600;
    }
    var isIdlePaused = audio.paused && state.pausedSinceAt !== null && (performance.now() - state.pausedSinceAt) >= 20000;
    return isIdlePaused ? 1500 : 500;
  }
  function schedulePoll() {
    pollState();
    setTimeout(schedulePoll, nextPollIntervalMs());
  }
  schedulePoll();
  if (!READ_ONLY) {
    setInterval(function() {
      if (!audio.paused && !audio.ended) {
        sendReport(false);
      }
    }, 1000);
  }
  wakeTick();

  if (!READ_ONLY && /CrKey|Chromecast/i.test(navigator.userAgent || "")) {
    try {
      var s = document.createElement("script");
      s.async = true;
      s.src = "https://www.gstatic.com/cast/sdk/libs/receiver/2.0.0/cast_receiver.js";
      s.onload = function() {
        try {
          if (window.cast && cast.receiver && cast.receiver.CastReceiverManager) {
            var mgr = cast.receiver.CastReceiverManager.getInstance();
            mgr.onSenderDisconnected = function() {};
            mgr.start({ statusText: "Metrolist Web Lyrics", maxInactivity: 600 });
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
