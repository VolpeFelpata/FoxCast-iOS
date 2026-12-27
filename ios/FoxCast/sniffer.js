// Rileva video e sottotitoli. WebKit non ha webRequest: si osserva la pagina dall'interno.
(function () {
  if (window.__foxcast) return;
  window.__foxcast = true;

  const INTERESTING = /\.(m3u8|mpd|mp4|webm|m4v|ts|vtt|srt)($|\?)/i;
  const TYPES = /mpegurl|dash\+xml|^video\/|mp2t|mpegts|text\/vtt|subrip/i;
  const seen = new Set();

  function thumb() {
    const v = document.querySelector("video[poster]");
    if (v && v.poster) return v.poster;
    const m = document.querySelector('meta[property="og:image"], meta[name="twitter:image"]');
    if (m && m.content) return m.content;
    const big = Array.from(document.images).find((i) => i.naturalWidth >= 200 && i.naturalHeight >= 120);
    return big ? big.src : "";
  }

  function report(raw, type, source, hasLength) {
    try {
      if (!raw) return;
      const url = new URL(raw, location.href).href;
      if (!/^https?:/i.test(url)) return;
      type = type || "";
      if (source !== "element" && !INTERESTING.test(url) && !TYPES.test(type)) return;
      const key = url + "|" + type + "|" + source;
      if (seen.has(key)) return;
      seen.add(key);
      window.webkit.messageHandlers.foxcast.postMessage({
        url, type, source, hasLength: !!hasLength,
        referer: location.href, userAgent: navigator.userAgent, thumb: thumb()
      });
    } catch (_) {}
  }

  const originalFetch = window.fetch;
  if (originalFetch) {
    window.fetch = function (input, init) {
      const p = originalFetch.apply(this, arguments);
      p.then((r) => {
        if (r.ok) report(r.url, r.headers.get("content-type"), "fetch", r.headers.get("content-length"));
      }, () => {});
      return p;
    };
  }

  const open = XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open = function () {
    this.addEventListener("readystatechange", function () {
      if (this.readyState !== 2 || this.status < 200 || this.status >= 300) return;
      report(this.responseURL, this.getResponseHeader("content-type"), "xhr", this.getResponseHeader("content-length"));
    });
    return open.apply(this, arguments);
  };

  try {
    new PerformanceObserver((list) => list.getEntries().forEach((e) => report(e.name, "", "resource", true)))
      .observe({ type: "resource", buffered: true });
  } catch (_) {}

  function scan() {
    document.querySelectorAll("video").forEach((v) => {
      report(v.currentSrc || v.src, "", "element", false);
      v.querySelectorAll("source").forEach((s) => report(s.src, s.type, "element", false));
    });
    document.querySelectorAll("track[src]").forEach((t) => report(t.src, "text/vtt", "element", true));
  }
  document.addEventListener("loadstart", scan, true);
  document.addEventListener("play", scan, true);
  setInterval(scan, 2000);
})();
