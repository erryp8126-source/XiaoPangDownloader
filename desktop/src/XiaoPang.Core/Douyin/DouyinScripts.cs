/*
 * YunX (云析) - A network drive share-link parser and high-speed downloader for Android.
 * Copyright (C) 2026 CYQawa
 * Ported to C# (.NET 8 Windows Desktop Prototype) from YunX DouyinParser.kt (1.9.1.29).
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

using System.Text.Json;

namespace XiaoPang.Core.Douyin;

/// <summary>
/// 抖音 WebView2 注入脚本与 UA 常量（直接沿用 YunX 1.9.1.29 提取与就绪逻辑）。
/// </summary>
public static class DouyinScripts
{
    public const string UaChrome =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/131.0.0.0 Safari/537.36";

    public const string UaIphone =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 " +
        "(KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1";

    public const string DouyinReferer = "https://www.douyin.com/";

    /// <summary>文档创建前注入：拦截页面自己的 aweme/v1/web/aweme/detail XHR 响应。</summary>
    public const string XhrDetailHookJs = """
(function () {
  try {
    if (window.__yunxDetailHookInstalled) return;
    window.__yunxDetailHookInstalled = true;
    var rawOpen = XMLHttpRequest.prototype.open;
    var rawSend = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function (method, url) {
      try { this.__yunxUrl = String(url || ''); } catch (e) { this.__yunxUrl = ''; }
      return rawOpen.apply(this, arguments);
    };
    XMLHttpRequest.prototype.send = function () {
      var xhr = this;
      try {
        xhr.addEventListener('load', function () {
          try {
            var url = xhr.__yunxUrl || '';
            if (url.indexOf('aweme/v1/web/aweme/detail') < 0) return;
            if (xhr.status !== 200) return;
            var text = '';
            try { text = xhr.responseText || ''; } catch (e) { text = ''; }
            if (!text) {
              try {
                var r = xhr.response;
                if (r) text = (typeof r === 'string') ? r : JSON.stringify(r);
              } catch (e) { text = ''; }
            }
            if (text) window.__yunxAwemeDetail = text;
          } catch (e) {}
        });
      } catch (e) {}
      return rawSend.apply(this, arguments);
    };
  } catch (e) {}
})()
""";

    private static string BuildSharedJsHelpers(string expectedId)
    {
        var quotedId = JsonSerializer.Serialize(expectedId ?? string.Empty);
        return $$"""
    var expectedId = {{quotedId}};
    function firstUrl(node) {
      if (!node) return '';
      var list = node.url_list || node.urlList || null;
      if (list && list.length) return String(list[0] || '');
      return '';
    }

    function keysOf(node) {
      if (!node || typeof node !== 'object') return '';
      var keys = [];
      for (var p in node) keys.push(p);
      return keys.join(',');
    }

    function motionUrl(item) {
      if (!item) return '';
      var v = item.video;
      if (!v) return '';
      var direct = firstUrl(v.playAddr) || firstUrl(v.play_addr)
          || firstUrl(v.playApi) || firstUrl(v.play_addr_h264)
          || firstUrl(v.downloadAddr) || firstUrl(v.download_addr);
      if (direct) return direct;
      var list = v.playAddr || v.play_addr || null;
      if (list && list.length) {
        var first = list[0];
        if (first) return String(first.src || first.url || '');
      }
      return '';
    }

    function pickVideoUrl(v) {
      if (!v) return '';
      var video = firstUrl(v.play_addr) || firstUrl(v.playAddr) || firstUrl(v.play_addr_h264);
      if (!video && v.playAddr && v.playAddr.length && v.playAddr[0]) {
        video = String(v.playAddr[0].src || v.playAddr[0].url || '');
      }
      if (!video && v.bit_rate && v.bit_rate.length) {
        for (var i = 0; i < v.bit_rate.length; i++) {
          var candidate = firstUrl(v.bit_rate[i].play_addr) || firstUrl(v.bit_rate[i].playAddr);
          if (candidate) { video = candidate; break; }
        }
      }
      return video ? video.replace('/playwm/', '/play/') : '';
    }

    function detailMatchesExpected(detail, wrapperAwemeId) {
      if (!expectedId) return true;
      var cid = String(wrapperAwemeId || (detail && (detail.awemeId || detail.aweme_id)) || '');
      return !cid || cid === expectedId;
    }

    function findPaceDetailInNode(node, depth) {
      if (!node || typeof node !== 'object' || depth > 10) return null;
      if (node.aweme && node.aweme.detail && detailMatchesExpected(node.aweme.detail, node.awemeId)) {
        return node.aweme.detail;
      }
      if (Array.isArray(node)) {
        for (var i = 0; i < node.length; i++) {
          var r = findPaceDetailInNode(node[i], depth + 1);
          if (r) return r;
        }
      } else {
        for (var k in node) {
          if (!Object.prototype.hasOwnProperty.call(node, k)) continue;
          var r2 = findPaceDetailInNode(node[k], depth + 1);
          if (r2) return r2;
        }
      }
      return null;
    }

    function readPaceSsrDetail() {
      var scripts = document.querySelectorAll('script');
      for (var i = 0; i < scripts.length; i++) {
        var t = (scripts[i].textContent || '').trim();
        if (t.indexOf('self.__pace_f.push(') !== 0 || t.indexOf('detail') < 0) continue;
        var inner = t.slice('self.__pace_f.push('.length).trim();
        if (inner.slice(-2) === ');') inner = inner.slice(0, -2);
        else if (inner.slice(-1) === ')') inner = inner.slice(0, -1);
        try {
          var outer = JSON.parse(inner);
          var flight = outer && outer[1];
          if (typeof flight !== 'string') continue;
          var lines = flight.split('\n');
          for (var l = 0; l < lines.length; l++) {
            var ln = lines[l];
            if (!ln) continue;
            var colon = ln.indexOf(':');
            if (colon < 0) continue;
            try {
              var row = JSON.parse(ln.slice(colon + 1));
              var d = findPaceDetailInNode(row, 0);
              if (d) return d;
            } catch (eLine) {}
          }
        } catch (eOuter) {}
      }
      return null;
    }

    var ssrNote = 'none';
    function readSsrDetail() {
      var node = document.querySelector('#RENDER_DATA');
      if (node && node.textContent) {
        try {
          var app = JSON.parse(decodeURIComponent(node.textContent)).app;
          if (app && app.videoDetail && detailMatchesExpected(app.videoDetail, '')) {
            ssrNote = 'rd-ok';
            return app.videoDetail;
          }
          ssrNote = 'rd-no-videoDetail';
        } catch (e) {
          ssrNote = 'rd-' + (e && e.name ? e.name : 'parse-fail');
        }
      } else {
        ssrNote = 'rd-missing';
      }
      try {
        var ssr = window.SSR_RENDER_DATA;
        if (ssr && ssr.app && ssr.app.videoDetail && detailMatchesExpected(ssr.app.videoDetail, '')) {
          ssrNote += '+global-ok';
          return ssr.app.videoDetail;
        }
        ssrNote += '+global-' + (typeof ssr);
      } catch (e) {}
      var pace = readPaceSsrDetail();
      if (pace) {
        ssrNote += '+pace-ok';
        return pace;
      }
      ssrNote += '+pace-missing';
      return null;
    }

    function imagesFrom(node) {
      if (!node || !node.length) return { images: [], motions: [], rawCount: 0, imgKeys: '', videoKeys: '' };
      var list = [];
      var mlist = [];
      for (var i = 0; i < node.length; i++) {
        var item = node[i];
        if (!item) continue;
        var u = firstUrl(item);
        if (!u && item.display_image) u = firstUrl(item.display_image);
        if (!u && item.owner_watermark_image) u = firstUrl(item.owner_watermark_image);
        if (u) {
          list.push(u);
          mlist.push(motionUrl(item));
        }
      }
      return {
        images: list,
        motions: mlist,
        rawCount: node.length,
        imgKeys: node.length ? keysOf(node[0]) : '',
        videoKeys: node.length ? keysOf(node[0] && node[0].video) : ''
      };
    }

    function domWorkImages() {
      var scope = document.querySelector('[data-e2e="feed-active-video"] [data-e2e="player-container"]')
          || document.querySelector('[data-e2e="note-detail"] [data-e2e="player-container"]')
          || document.querySelector('[data-e2e="feed-active-video"]')
          || document.querySelector('[data-e2e="note-detail"]')
          || document;
      var inActiveFeed = !!(scope !== document && scope.closest && scope.closest('[data-e2e="feed-active-video"]'));
      var blockedE2e = {
        'comment-list': 1,
        'comment-item': 1,
        'related-video': 1,
        'related-video-card': 1,
        'related-video-card-login-guide': 1,
        'user-post-list': 1,
        'user-post-item': 1,
        'user-like-list': 1,
        'feed-recommend': 1,
        'live-avatar': 1,
        'user-info': 1,
        'recommend-list': 1
      };
      var result = [];
      var seenKeys = {};
      var all = scope.querySelectorAll('img');
      for (var i = 0; i < all.length; i++) {
        var img = all[i];
        var src = img.src || '';
        if (src.indexOf('douyinpic') < 0) continue;
        if (src.indexOf('WEBPC_RELATED') >= 0 || src.indexOf('biz_tag=aweme_comment') >= 0
            || src.indexOf('biz_tag=pcweb_cover') >= 0) continue;
        var isWork = src.indexOf('biz_tag=aweme_images') >= 0 || src.indexOf('tplv-dy-aweme-images') >= 0;
        if (!isWork) continue;
        var rejected = false;
        var cur = img;
        while (cur && cur !== scope && cur !== document.body) {
          if (cur.getAttribute) {
            var e2e = cur.getAttribute('data-e2e') || '';
            if (blockedE2e[e2e]) { rejected = true; break; }
            if (e2e === 'feed-video' && !inActiveFeed) { rejected = true; break; }
          }
          cur = cur.parentElement;
        }
        if (rejected) continue;
        var anchor = img.closest ? img.closest('a') : null;
        if (anchor) {
          var href = anchor.getAttribute('href') || '';
          if (href.indexOf('/user/') >= 0) continue;
          if (expectedId) {
            var lm = href.match(/\/(?:note|video)\/(\d+)/);
            if (lm && lm[1] && lm[1] !== expectedId) continue;
          }
        }
        var km = src.match(/tos-cn-[^\/]+\/[^~?]+/);
        var dedupeKey = km ? km[0] : src;
        if (!seenKeys[dedupeKey]) {
          seenKeys[dedupeKey] = true;
          result.push(src);
        }
      }
      return result;
    }
""";
    }

    public static string BuildPrimaryReadyCheckJs(string expectedId) => $$"""
(function () {
  try {
    var raw = window.__yunxAwemeDetail;
    if (typeof raw === 'string' && raw.length > 0) return true;
{{BuildSharedJsHelpers(expectedId)}}
    var ssr = readSsrDetail();
    if (!ssr) return false;
    var ssrNode = (ssr.images && ssr.images.length) ? ssr.images
        : (ssr.image_post_info && ssr.image_post_info.images);
    if (imagesFrom(ssrNode).images.length > 0) return true;
    if (pickVideoUrl(ssr.video)) return true;
    return false;
  } catch (e) {
    return false;
  }
})()
""";

    public static string BuildDomFallbackReadyCheckJs(string expectedId) => $$"""
(function () {
  try {
{{BuildSharedJsHelpers(expectedId)}}
    return domWorkImages().length > 0;
  } catch (e) {
    return false;
  }
})()
""";

    public static string BuildExtractJs(string expectedId) => $$"""
(function () {
  try {
{{BuildSharedJsHelpers(expectedId)}}
    function hookDetail() {
      var raw = window.__yunxAwemeDetail || '';
      if (!raw) return null;
      try {
        var root = JSON.parse(raw);
        return root.aweme_detail || root.awemeDetail || (root.data && root.data.aweme_detail) || null;
      } catch (e) { return null; }
    }

    var hooked = hookDetail();
    var ssr = readSsrDetail();

    var ssrNode = (ssr && ssr.images && ssr.images.length) ? ssr.images
        : (ssr && ssr.image_post_info && ssr.image_post_info.images);
    var ssrPicked = imagesFrom(ssrNode);

    var hookNode = (hooked && hooked.images && hooked.images.length) ? hooked.images
        : (hooked && hooked.image_post_info && hooked.image_post_info.images);
    var hookPicked = imagesFrom(hookNode);

    var domImgs = domWorkImages();

    var v = (hooked && hooked.video) || (ssr && ssr.video) || null;
    var video = pickVideoUrl(v);

    var d = hooked || ssr;
    var author = '';
    if (d && d.author) author = d.author.nickname || d.author.unique_id || '';
    if (!author && d && d.authorInfo) author = d.authorInfo.nickname || d.authorInfo.nickName || '';

    function normalizeMediaUrl(raw) {
      if (typeof raw !== 'string') return '';
      var s = raw.trim();
      if (!s) return '';
      if (s.indexOf('//') === 0) s = 'https:' + s;
      if (s.indexOf('http://') === 0 || s.indexOf('https://') === 0) return s;
      return '';
    }

    function pickMusicUrl(m) {
      if (!m) return '';
      var pu = m.playUrl || m.play_url || null;
      if (!pu) return '';
      if (typeof pu === 'string') return normalizeMediaUrl(pu);
      var u = normalizeMediaUrl(firstUrl(pu));
      if (u) return u;
      if (typeof pu.uri === 'string') {
        var uriUrl = normalizeMediaUrl(pu.uri);
        if (uriUrl) return uriUrl;
      }
      if (Array.isArray(pu)) {
        for (var i = 0; i < pu.length; i++) {
          var item = pu[i];
          if (!item) continue;
          var cand = typeof item === 'string' ? item : String(item.src || item.url || '');
          var norm = normalizeMediaUrl(cand);
          if (norm) return norm;
        }
      }
      return '';
    }

    var m = (hooked && hooked.music) || (ssr && ssr.music) || null;
    var musicUrl = pickMusicUrl(m);
    if (!musicUrl && ssr && ssr.music && ssr.music !== m) {
      m = ssr.music;
      musicUrl = pickMusicUrl(m);
    }
    var musicTitle = (m && m.title) ? String(m.title) : '';
    var musicAuthor = (m && (m.author || m.ownerNickname || m.owner_nickname)) ? String(m.author || m.ownerNickname || m.owner_nickname) : '';
    var rawDur = m ? m.duration : null;
    var parsedDur = typeof rawDur === 'number'
      ? rawDur
      : (typeof rawDur === 'string' && rawDur.trim() !== '' ? Number(rawDur.trim()) : NaN);
    var musicDuration = isFinite(parsedDur) && parsedDur > 0 ? Math.round(parsedDur) : 0;

    var title = (d && d.desc) || '';
    if (!title) {
      var pageTitle = document.title || '';
      var tail = pageTitle.lastIndexOf(' - 抖音');
      if (tail > 0) pageTitle = pageTitle.substring(0, tail);
      title = pageTitle;
    }

    return {
      awemeId: String((d && (d.awemeId || d.aweme_id)) || expectedId || ''),
      title: title,
      desc: (d && d.desc) || '',
      author: author,
      video: video,
      musicUrl: musicUrl,
      musicTitle: musicTitle,
      musicAuthor: musicAuthor,
      musicDuration: musicDuration,
      ssr: ssrNote,
      ssrImages: ssrPicked.images,
      ssrMotions: ssrPicked.motions,
      ssrRawCount: ssrPicked.rawCount,
      ssrImgKeys: ssrPicked.imgKeys,
      ssrVideoKeys: ssrPicked.videoKeys,
      hookImages: hookPicked.images,
      hookMotions: hookPicked.motions,
      hookRawCount: hookPicked.rawCount,
      hookImgKeys: hookPicked.imgKeys,
      hookVideoKeys: hookPicked.videoKeys,
      domImages: domImgs,
      cover: (v && (firstUrl(v.cover) || firstUrl(v.origin_cover))) || ''
    };
  } catch (e) {
    return { error: 'js: ' + e };
  }
})()
""";
}
