function findBestThumb() {
  const posterVideo = document.querySelector("video[poster]");
  if (posterVideo && posterVideo.poster) return posterVideo.poster;

  const og = document.querySelector('meta[property="og:image"]');
  if (og && og.content) return og.content;

  const tw = document.querySelector('meta[name="twitter:image"]');
  if (tw && tw.content) return tw.content;

  const imgs = Array.from(document.querySelectorAll("img"));
  const big = imgs.find((i) => i.naturalWidth >= 200 && i.naturalHeight >= 120 && i.src);
  return big ? big.src : "";
}

function sendThumb() {
  const thumb = findBestThumb();
  if (thumb && thumb.startsWith("http")) {
    browser.runtime.sendMessage({ type: "foxcast_thumb", thumb }).catch(() => {});
  }
}

sendThumb();
setTimeout(sendThumb, 2000);
