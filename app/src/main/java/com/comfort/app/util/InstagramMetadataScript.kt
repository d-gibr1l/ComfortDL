package com.comfort.app.util

/**
 * Builds the one-shot, read-only JS snippet run after an Instagram page finishes loading in
 * [BackgroundBrowserExtractor]. Creates no window globals, touches no prototypes, makes no
 * network requests, and mutates nothing in the DOM.
 */
internal object InstagramMetadataScript {

    fun build(shortcode: String, story: BackgroundBrowserExtractor.StoryTarget?): String {
        val safeCode = shortcode.replace("\\", "").replace("'", "")
        val safeStoryUser = (story?.username ?: "").lowercase().replace("\\", "").replace("'", "")
        val safeStoryPk = (story?.itemPk ?: "").replace("\\", "").replace("'", "")
        val safeHighlightId = (story?.highlightId ?: "").replace("\\", "").replace("'", "")
        val isStoryFlag = if (story != null) "true" else "false"
        return """
            (function(){
              try {
                var targetCode = '$safeCode';
                var isStory = $isStoryFlag;
                var targetStoryUser = '$safeStoryUser';
                var targetStoryPk = '$safeStoryPk';
                var targetHighlightId = '$safeHighlightId';
                var m = function(s){ var e = document.querySelector(s); return e ? (e.getAttribute('content') || '').trim() : ''; };
                var h1El = document.querySelector('h1');
                var h1 = (h1El && h1El.innerText) ? h1El.innerText.trim() : '';
                var authorEl = document.querySelector('article header a[href^="/"], main header a[href^="/"], header a[href^="/"]');
                var author = (authorEl && authorEl.innerText) ? authorEl.innerText.trim() : '';
                var slides = [];
                var jsonCaption = '';
                var jsonAuthor = '';
                var dashManifest = '';
                var takenAt = 0;
                var cover = '';
                // A small version (the card is small, and on a slow network the largest,
                // megabytes, didn't show before the download was done): from the sizes listed,
                // else the 640 px square, only then the full picture.
                var smallRes = function(arr){
                  if (!Array.isArray(arr)) return '';
                  var pick = null;
                  for (var i = 0; i < arr.length; i++) {
                    var w = arr[i].config_width || 0;
                    if (!arr[i].src || w < 320) continue;
                    if (!pick || w < pick.config_width) pick = arr[i];
                  }
                  return pick ? pick.src : '';
                };
                var smallOf = function(n){
                  if (!n) return '';
                  return (n.image_versions2 && smallCand(n.image_versions2.candidates)) ||
                    smallRes(n.thumbnail_resources) || smallRes(n.display_resources) || n.thumbnail_src || '';
                };
                // The page's own pictures list each in a few sizes (srcset), each its own signed
                // link (a size can't be asked for in the link): the cover's smallest there, of 320
                // px or more. The post's data can have only the full one (2.3 MB, recorded).
                var smallShown = function(url){
                  if (!url) return '';
                  var name = (url.split('?')[0].split('/').pop() || '');
                  if (!name) return '';
                  var pick = '', pickW = 0;
                  var imgs = document.querySelectorAll('img[srcset]');
                  for (var i = 0; i < imgs.length; i++) {
                    var parts = (imgs[i].getAttribute('srcset') || '').split(',');
                    for (var j = 0; j < parts.length; j++) {
                      var bits = parts[j].trim().split(/\s+/);
                      var u = bits[0] || '';
                      var w = parseInt((bits[1] || '').replace('w', ''), 10) || 0;
                      if (u.indexOf(name) < 0 || w < 320) continue;
                      if (!pick || w < pickW) { pick = u; pickW = w; }
                    }
                  }
                  return pick.replace(/&amp;/g, '&');
                };
                var coverOf = function(n){
                  if (cover || !n) return;
                  cover = smallOf(n) || n.display_url || '';
                };
                var when = function(n){ var t = n && (n.taken_at || n.taken_at_timestamp); if (typeof t === 'number' && t > 0) takenAt = t; };
                // A version's width: as listed, else from its link ("..._s640x640_..." or
                // "p750x750" in its stp; a logged-out page lists the versions without widths, and
                // the full picture was taken as the cover, 2.3 MB).
                var candWidth = function(c){
                  if (c.width) return c.width;
                  var m2 = /[?&]stp=[^&]*?[_.-]?[spc](\d{2,4})x(\d{2,4})/.exec(c.url || '');
                  return m2 ? Math.max(parseInt(m2[1], 10), parseInt(m2[2], 10)) : 0;
                };
                var smallCand = function(arr){
                  if (!Array.isArray(arr) || !arr.length) return '';
                  var pick = null, pickW = 0;
                  for (var i = 0; i < arr.length; i++) {
                    var w = candWidth(arr[i]);
                    if (!arr[i].url || w < 320) continue;
                    if (!pick || w < pickW) { pick = arr[i]; pickW = w; }
                  }
                  return pick ? pick.url : bestCand(arr);
                };
                // A version's size: as listed, else from its link's stp ("p1080x1080"); a link
                // with an stp naming no size is the original, larger than any sized one. Signed
                // out the sizes aren't listed, and the first was taken: the original only because
                // it's listed first.
                var candArea = function(c){
                  if (c.width && c.height) return c.width * c.height;
                  var w = candWidth(c);
                  if (w) return w * w;
                  return /[?&]stp=/.test(c.url || '') ? 1e9 : 0;
                };
                var bestCand = function(arr){
                  if (!Array.isArray(arr) || !arr.length) return '';
                  var best = arr[0];
                  var bestArea = candArea(best);
                  for (var i = 1; i < arr.length; i++) {
                    var area = candArea(arr[i]);
                    if (area > bestArea) { best = arr[i]; bestArea = area; }
                  }
                  return best && best.url ? best.url : '';
                };
                // Each slide with a small picture of it (a video's: its cover), for the preview's
                // picker: it showed the full files, downloaded again when Download was tapped.
                var extractItem = function(item){
                  var got = extractItemFull(item);
                  if (got) { var th = smallOf(item); if (th) got.thumb = th; }
                  return got;
                };
                var extractItemFull = function(item){
                  if (!item || typeof item !== 'object') return null;
                  if (Array.isArray(item.video_versions) && item.video_versions.length) {
                    var vu = bestCand(item.video_versions);
                    var vs = [];
                    for (var vi = 0; vi < item.video_versions.length; vi++) {
                      var v = item.video_versions[vi];
                      if (v && v.url) vs.push({ url: v.url, w: v.width || 0, h: v.height || 0 });
                    }
                    if (vu) return { url: vu, isVideo: true, versions: vs, dur: item.video_duration || 0 };
                  }
                  if (item.video_url) return { url: item.video_url, isVideo: true, dur: item.video_duration || 0 };
                  if (item.image_versions2 && Array.isArray(item.image_versions2.candidates)) {
                    var iu = bestCand(item.image_versions2.candidates);
                    if (iu) return { url: iu, isVideo: false };
                  }
                  if (item.display_url) return { url: item.display_url, isVideo: false };
                  return null;
                };
                var captionOf = function(n){
                  if (!n) return '';
                  if (n.caption && n.caption.text) return n.caption.text;
                  var e = n.edge_media_to_caption && n.edge_media_to_caption.edges;
                  if (Array.isArray(e) && e.length && e[0] && e[0].node && e[0].node.text) return e[0].node.text;
                  return '';
                };
                var isVideoStub = function(n){
                  return !!(n && (n.is_video || n.media_type === 2 || n.product_type === 'clips' || /video/i.test(n.__typename || '')));
                };
                var isCarouselStub = function(n){
                  return !!(n && (n.media_type === 8 || /sidecar/i.test(n.__typename || '')));
                };
                var itemMatchesPk = function(it, want){
                  if (!it || typeof it !== 'object' || !want) return false;
                  if (it.id !== undefined && it.id !== null && String(it.id).split('_')[0] === want) return true;
                  if (it.pk !== undefined && it.pk !== null && String(it.pk) === want) return true;
                  return false;
                };
                var reelUserOf = function(r){
                  return ((r && r.user && r.user.username) || (r && r.owner && r.owner.username) || '').toLowerCase();
                };
                var extractStoryReels = function(reelList){
                  if (!Array.isArray(reelList) || !reelList.length) return;
                  var pickedReel = null;
                  for (var ri = 0; ri < reelList.length; ri++) {
                    var r = reelList[ri];
                    if (!r || !Array.isArray(r.items) || !r.items.length) continue;
                    if (targetHighlightId) {
                      var rid = String(r.id || '');
                      if (rid === 'highlight:' + targetHighlightId || rid === targetHighlightId) { pickedReel = r; break; }
                    } else if (targetStoryPk) {
                      for (var ii = 0; ii < r.items.length; ii++) {
                        if (itemMatchesPk(r.items[ii], targetStoryPk)) { pickedReel = r; break; }
                      }
                      if (pickedReel) break;
                    } else if (targetStoryUser) {
                      if (reelUserOf(r) === targetStoryUser) { pickedReel = r; break; }
                    }
                  }
                  if (!pickedReel && targetHighlightId && reelList.length === 1 && Array.isArray(reelList[0].items) && reelList[0].items.length) {
                    if (String(reelList[0].id || '').indexOf(targetHighlightId) !== -1) pickedReel = reelList[0];
                  }
                  if (!pickedReel) return;
                  var items = pickedReel.items;
                  if (targetStoryPk) {
                    var matched = [];
                    for (var mi = 0; mi < items.length; mi++) {
                      if (itemMatchesPk(items[mi], targetStoryPk)) matched.push(items[mi]);
                    }
                    items = matched;
                  }
                  if (!items.length) return;
                  var extracted = [];
                  for (var si2 = 0; si2 < items.length; si2++) {
                    var st = extractItem(items[si2]);
                    if (st) extracted.push(st);
                  }
                  if (!extracted.length) return;
                  slides = extracted;
                  if (!cover) cover = smallOf(items[0]) || '';
                  coverOf(items[0]);
                  when(items[0]);
                  if (items.length === 1) {
                    var sdm = items[0].video_dash_manifest || (items[0].dash_info && items[0].dash_info.video_dash_manifest) || '';
                    if (typeof sdm === 'string' && sdm.indexOf('<MPD') !== -1) dashManifest = sdm;
                    var scap = captionOf(items[0]);
                    if (scap) jsonCaption = scap;
                  }
                  if (targetHighlightId && pickedReel.title) jsonCaption = String(pickedReel.title);
                  var rUser = (pickedReel.user && pickedReel.user.username) || (pickedReel.owner && pickedReel.owner.username) || (items[0].user && items[0].user.username) || '';
                  if (rUser) jsonAuthor = rUser;
                };
                var hasDecisive = function(){
                  if (isStory) return slides.length > 0;
                  return slides.length > 1 || !!dashManifest || (slides.length === 1 && slides[0].isVideo);
                };
                var visit = function(node, depth){
                  if (!node || typeof node !== 'object' || depth > 26 || hasDecisive()) return;
                  if (Array.isArray(node)) {
                    for (var i = 0; i < node.length; i++) { visit(node[i], depth + 1); if (hasDecisive()) return; }
                    return;
                  }
                  if (isStory) {
                    var reelList = null;
                    if (Array.isArray(node.reels_media)) {
                      reelList = node.reels_media;
                    } else if (node.xdt_api__v1__feed__reels_media && Array.isArray(node.xdt_api__v1__feed__reels_media.reels_media)) {
                      reelList = node.xdt_api__v1__feed__reels_media.reels_media;
                    } else if (Array.isArray(node.edges) && node.edges.length) {
                      var edgeReels = [];
                      for (var ei = 0; ei < node.edges.length; ei++) {
                        var en = node.edges[ei] && node.edges[ei].node;
                        if (en && Array.isArray(en.items)) edgeReels.push(en);
                      }
                      if (edgeReels.length) reelList = edgeReels;
                    } else if (node.reels && typeof node.reels === 'object' && !Array.isArray(node.reels)) {
                      var rk = Object.keys(node.reels);
                      var rVals = [];
                      for (var rki = 0; rki < rk.length; rki++) {
                        var rv = node.reels[rk[rki]];
                        if (rv && Array.isArray(rv.items)) rVals.push(rv);
                      }
                      if (rVals.length) reelList = rVals;
                    }
                    if (reelList) {
                      extractStoryReels(reelList);
                      if (hasDecisive()) return;
                    }
                    var skeys = Object.keys(node);
                    for (var sidx = 0; sidx < skeys.length; sidx++) {
                      var sv = node[skeys[sidx]];
                      if (sv && typeof sv === 'object') { visit(sv, depth + 1); if (hasDecisive()) return; }
                    }
                    return;
                  }
                  var code = node.code || node.shortcode || '';
                  var matchesCode = !targetCode || code === targetCode;
                  if (matchesCode && Array.isArray(node.carousel_media) && node.carousel_media.length > 0) {
                    if (!cover) cover = smallOf(node.carousel_media[0]) || smallOf(node);
                    coverOf(node.carousel_media[0]);
                    slides = [];
                    for (var j = 0; j < node.carousel_media.length; j++) {
                      var s = extractItem(node.carousel_media[j]);
                      if (s) slides.push(s);
                    }
                    var cap1 = captionOf(node);
                    if (cap1) jsonCaption = cap1;
                    if (node.user && node.user.username) jsonAuthor = node.user.username;
                    when(node);
                    return;
                  }
                  if (matchesCode && node.edge_sidecar_to_children && Array.isArray(node.edge_sidecar_to_children.edges)) {
                    var firstEdge = node.edge_sidecar_to_children.edges[0];
                    if (!cover) cover = smallOf(firstEdge && firstEdge.node) || smallOf(node);
                    coverOf(node);
                    slides = [];
                    var edges = node.edge_sidecar_to_children.edges;
                    for (var k = 0; k < edges.length; k++) {
                      var s2 = extractItem(edges[k] && edges[k].node);
                      if (s2) slides.push(s2);
                    }
                    var cap2 = captionOf(node);
                    if (cap2) jsonCaption = cap2;
                    if (node.owner && node.owner.username) jsonAuthor = node.owner.username;
                    when(node);
                    return;
                  }
                  if (targetCode && code === targetCode && (node.image_versions2 || node.video_versions || node.display_url || node.video_url || node.video_dash_manifest || (node.dash_info && node.dash_info.video_dash_manifest))) {
                    coverOf(node);
                    var single = extractItem(node);
                    if (single && single.isVideo) {
                      slides = [single];
                    } else if (single && !isVideoStub(node) && !isCarouselStub(node) && slides.length === 0) {
                      slides = [single];
                    }
                    var dm = node.video_dash_manifest || (node.dash_info && node.dash_info.video_dash_manifest) || '';
                    if (typeof dm === 'string' && dm.indexOf('<MPD') !== -1) dashManifest = dm;
                    var cap3 = captionOf(node);
                    if (cap3 && cap3.length > jsonCaption.length) jsonCaption = cap3;
                    if (node.user && node.user.username) jsonAuthor = node.user.username;
                    if (!jsonAuthor && node.owner && node.owner.username) jsonAuthor = node.owner.username;
                    when(node);
                    return;
                  }
                  var keys = Object.keys(node);
                  for (var idx = 0; idx < keys.length; idx++) {
                    var v = node[keys[idx]];
                    if (v && typeof v === 'object') { visit(v, depth + 1); if (hasDecisive()) return; }
                  }
                };
                var scripts = document.querySelectorAll('script[type="application/json"]');
                for (var si = 0; si < scripts.length && !hasDecisive(); si++) {
                  var txt = scripts[si].textContent || '';
                  if (isStory) {
                    if (txt.indexOf('reels_media') === -1 && txt.indexOf('PolarisStories') === -1) continue;
                  } else {
                    if (txt.indexOf('carousel_media') === -1 && txt.indexOf('edge_sidecar_to_children') === -1 && (!targetCode || txt.indexOf(targetCode) === -1)) continue;
                  }
                  try { visit(JSON.parse(txt), 0); } catch (e) {}
                }
                return JSON.stringify({
                  title: (document.title || '').trim(),
                  ogTitle: m('meta[property="og:title"]'),
                  ogDesc: m('meta[property="og:description"]') || m('meta[name="description"]'),
                  h1: h1,
                  author: author,
                  jsonCaption: jsonCaption,
                  jsonAuthor: jsonAuthor,
                  dashManifest: dashManifest,
                  takenAt: takenAt,
                  cover: smallShown(cover) || cover || m('meta[property="og:image"]'),
                  slides: slides
                });
              } catch (e) { return '{}'; }
            })()
        """.trimIndent()
    }
}
