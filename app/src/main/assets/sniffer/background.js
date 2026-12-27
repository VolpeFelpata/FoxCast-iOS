const VIDEO_EXT_RE = /\.(m3u8|mpd|mp4|webm|m4v)(\?.*)?$/i;
const SUB_EXT_RE = /\.(vtt|srt)(\?.*)?$/i;

// Esclude segmenti HLS/DASH, file di inizializzazione, solo audio e asset vari
const IGNORE_URL_RE = /\.(m4s|m4a|aac|mp3|ogg|wav|key|jpg|jpeg|png|webp|gif|svg|css|js|woff2?|json)(\?.*)?$/i;
const IGNORE_NAME_RE = /(?:^|\/)(init|blank|empty|pixel|spacer|preview|thumb|sprite|teaser)\.(mp4|m4s|webm)|\/(segments?|chunks?|frags?)\//i;

// Solo MIME di veri video / manifest (esclude video/mp2t e video/iso.segment)
const MIME_VIDEO_RE = /^(application\/vnd\.apple\.mpegurl|application\/x-mpegurl|application\/dash\+xml|video\/mp4|video\/webm|video\/x-m4v)\b/i;
const MIME_IGNORE_RE = /iso\.segment/i;
const TS_URL_RE = /\.ts(\?.*)?$/i;
const TS_MIME_RE = /(mp2t|mpegts)/i;
const MIME_SUB_RE = /^(text\/vtt|application\/x-subrip)\b/i;

// Parametri dinamici da ignorare quando si controllano i duplicati
const VOLATILE_PARAMS = new Set([
  "range", "bytestart", "byteend", "rn", "rbuf", "ts", "timestamp", "_", "cb", "t"
]);

const requestHeadersMap = new Map();
const tabThumbs = new Map();
const tabsWithHls = new Set(); // in queste schede i .ts sono segmenti
const tabSentKeys = new Map(); // tabId -> Set di URL normalizzati
const tabMasterDirs = new Map(); // tabId -> Set di directory base che hanno già un master.m3u8

function getTabSet(map, tabId) {
  const key = tabId != null ? tabId : -1;
  if (!map.has(key)) map.set(key, new Set());
  return map.get(key);
}

browser.tabs.onUpdated.addListener((tabId, changeInfo) => {
  if (changeInfo.status === "loading" && changeInfo.url) {
    tabSentKeys.delete(tabId);
    tabMasterDirs.delete(tabId);
    tabsWithHls.delete(tabId);
  }
});

browser.tabs.onRemoved.addListener((tabId) => {
  tabSentKeys.delete(tabId);
  tabMasterDirs.delete(tabId);
  tabThumbs.delete(tabId);
  tabsWithHls.delete(tabId);
});

browser.runtime.onMessage.addListener((msg, sender) => {
  if (msg && msg.type === "foxcast_thumb" && msg.thumb && sender.tab) {
    tabThumbs.set(sender.tab.id, msg.thumb);
  }
});

function isIgnoredUrl(url) {
  if (!url || !/^https?:\/\//i.test(url)) return true;
  if (url.includes("127.0.0.1") || url.includes(":8080/")) return true;
  try {
    const u = new URL(url);
    if (IGNORE_URL_RE.test(u.pathname)) return true;
    if (IGNORE_NAME_RE.test(u.pathname)) return true;
  } catch (_) {
    return true;
  }
  return false;
}

function normalizeUrlKey(url) {
  try {
    const u = new URL(url);
    const kept = [];
    u.searchParams.forEach((v, k) => {
      if (!VOLATILE_PARAMS.has(k.toLowerCase())) {
        kept.push(`${k}=${v}`);
      }
    });
    kept.sort();
    return `${u.origin}${u.pathname}${kept.length ? "?" + kept.join("&") : ""}`.toLowerCase();
  } catch (_) {
    return url.toLowerCase();
  }
}

function getBaseDir(url) {
  try {
    const u = new URL(url);
    const idx = u.pathname.lastIndexOf("/");
    const dir = idx >= 0 ? u.pathname.slice(0, idx + 1) : "/";
    return `${u.origin}${dir}`.toLowerCase();
  } catch (_) {
    return "";
  }
}

function isMasterPlaylist(url) {
  try {
    const p = new URL(url).pathname.toLowerCase();
    return /\/(master|playlist|manifest)[^/]*\.m3u8$/.test(p);
  } catch (_) {
    return false;
  }
}

function isSubPlaylist(url) {
  try {
    const p = new URL(url).pathname.toLowerCase();
    if (!p.endsWith(".m3u8")) return false;
    return !isMasterPlaylist(url) &&
      /(?:index|chunklist|level|video|audio|track|stream|\b(240|360|480|540|720|1080|1440|2160)p?\b)/i.test(p);
  } catch (_) {
    return false;
  }
}

function sendMedia(kind, url, tabId, format = "") {
  // YouTube passa solo dal player ufficiale
  if (/^https?:\/\/[^/]*(youtube\.com|googlevideo\.com)\//i.test(url)) return;
  if (isIgnoredUrl(url)) return;
  if (/\.m3u8(\?|$)/i.test(url)) tabsWithHls.add(tabId);

  const sentSet = getTabSet(tabSentKeys, tabId);
  const normKey = normalizeUrlKey(url);
  if (sentSet.has(normKey)) return;

  if (kind === "video") {
    const dir = getBaseDir(url);
    const masterDirs = getTabSet(tabMasterDirs, tabId);

    if (isMasterPlaylist(url)) {
      if (dir) masterDirs.add(dir);
    } else if (isSubPlaylist(url) && dir && masterDirs.has(dir)) {
      // Esiste già un master.m3u8 nella stessa cartella: salta i singoli livelli
      return;
    }
  }

  sentSet.add(normKey);

  const h = requestHeadersMap.get(url) || {};
  browser.runtime.sendNativeMessage("foxcast", {
    kind,
    url,
    format,
    referer: h.referer || "",
    userAgent: h.userAgent || navigator.userAgent || "",
    cookie: h.cookie || "",
    thumb: (tabId != null && tabThumbs.get(tabId)) || ""
  }).catch(() => {});
}

browser.webRequest.onBeforeSendHeaders.addListener(
  (details) => {
    const url = details.url;
    if (!url || !/^https?:\/\//i.test(url) || url.includes("127.0.0.1") || url.includes(":8080/")) return;

    const h = { referer: "", userAgent: "", cookie: "" };
    for (const item of details.requestHeaders || []) {
      const name = item.name.toLowerCase();
      if (name === "referer") h.referer = item.value;
      if (name === "user-agent") h.userAgent = item.value;
      if (name === "cookie") h.cookie = item.value;
    }
    requestHeadersMap.set(url, h);
    if (requestHeadersMap.size > 400) {
      requestHeadersMap.delete(requestHeadersMap.keys().next().value);
    }

    if (isIgnoredUrl(url)) return;

    if (SUB_EXT_RE.test(url)) {
      sendMedia("subtitle", url, details.tabId);
    } else if (VIDEO_EXT_RE.test(url)) {
      sendMedia("video", url, details.tabId);
    }
  },
  { urls: ["<all_urls>"] },
  ["requestHeaders"]
);

browser.webRequest.onHeadersReceived.addListener(
  (details) => {
    const url = details.url;
    if (isIgnoredUrl(url)) return;

    const headers = details.responseHeaders || [];
    const ctHeader = headers.find((h) => h.name.toLowerCase() === "content-type");
    const ct = ctHeader ? ctHeader.value.trim() : "";

    if (MIME_IGNORE_RE.test(ct)) return;

    // Diretta .ts: flusso continuo (senza Content-Length) oppure link aperto direttamente.
    // I segmenti HLS hanno di norma una lunghezza e arrivano dopo una playlist .m3u8.
    if (TS_MIME_RE.test(ct) || TS_URL_RE.test(url.split("?")[0])) {
      if (details.statusCode < 200 || details.statusCode >= 300 || /^text\//i.test(ct)) return;
      const hasLength = headers.some((h) => h.name.toLowerCase() === "content-length" && Number(h.value) > 0);
      if (details.type === "main_frame" || (!hasLength && !tabsWithHls.has(details.tabId))) {
        sendMedia("video", url, details.tabId, "ts");
      }
      return;
    }

    // Scarta MP4 minuscoli (es. clip vuote o tracker < 150 KB)
    if (/^video\/(mp4|webm|x-m4v)/i.test(ct)) {
      const clHeader = headers.find((h) => h.name.toLowerCase() === "content-length");
      const len = clHeader ? parseInt(clHeader.value, 10) : 0;
      if (len > 0 && len < 150 * 1024) return;
    }

    if (MIME_SUB_RE.test(ct)) {
      sendMedia("subtitle", url, details.tabId);
    } else if (MIME_VIDEO_RE.test(ct)) {
      sendMedia("video", url, details.tabId);
    }
  },
  { urls: ["<all_urls>"] },
  ["responseHeaders"]
);
