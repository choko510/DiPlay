(function () {
  'use strict';

  const pageWin = typeof window.wrappedJSObject !== 'undefined' ? window.wrappedJSObject : window;
  const AV1_REGEX = /\bav01\b/i;
  const AVC_REGEX = /\bavc1\b/i;
  const MAX_SPLIT_HEIGHT = 720;
  const MAX_SPLIT_FPS = 31;

  function isAv1Type(type) {
    return typeof type === 'string' && AV1_REGEX.test(type);
  }

  function isAvcType(type) {
    return typeof type === 'string' && AVC_REGEX.test(type);
  }

  function isFullscreen() {
    try {
      return Boolean(document.fullscreenElement || document.webkitFullscreenElement);
    } catch (_) {
      return false;
    }
  }

  // Prefer hardware-decodable codecs by blocking software AV1 in MediaSource/HTMLMediaElement.
  try {
    const ms = pageWin.MediaSource;
    if (ms && typeof ms.isTypeSupported === 'function') {
      const origIsTypeSupported = ms.isTypeSupported.bind(ms);
      const wrapped = function (type) {
        if (isAv1Type(type)) return false;
        return origIsTypeSupported(type);
      };
      if (typeof exportFunction === 'function') {
        ms.isTypeSupported = exportFunction(wrapped, pageWin);
      } else {
        ms.isTypeSupported = wrapped;
      }
    }
  } catch (_) {
    // Ignore if MediaSource is unavailable or non-writable.
  }

  try {
    const proto = pageWin.HTMLMediaElement && pageWin.HTMLMediaElement.prototype;
    if (proto && typeof proto.canPlayType === 'function') {
      const origCanPlayType = proto.canPlayType;
      const wrapped = function (type) {
        if (isAv1Type(type)) return '';
        return origCanPlayType.call(this, type);
      };
      if (typeof exportFunction === 'function') {
        proto.canPlayType = exportFunction(wrapped, pageWin);
      } else {
        proto.canPlayType = wrapped;
      }
    }
  } catch (_) {
    // Ignore if HTMLMediaElement.prototype is non-writable.
  }

  // Guide YouTube ABR toward 30fps and <=720p while in split pane without breaking manual selection.
  try {
    const mc = pageWin.navigator && pageWin.navigator.mediaCapabilities;
    if (mc && typeof mc.decodingInfo === 'function') {
      const origDecodingInfo = mc.decodingInfo.bind(mc);
      const cloneResult = function (obj) {
        return typeof cloneInto === 'function' ? cloneInto(obj, pageWin) : obj;
      };
      const wrapped = function (config) {
        const video = config && config.video;
        const contentType = video && video.contentType;
        if (isAv1Type(contentType)) {
          return pageWin.Promise.resolve(
            cloneResult({ supported: false, smooth: false, powerEfficient: false })
          );
        }
        return origDecodingInfo(config).then(function (info) {
          if (!video || !info || !info.supported) return info;
          const framerate = Number(video.framerate) || 0;
          const height = Number(video.height) || 0;
          const overSplitBudget =
            framerate > MAX_SPLIT_FPS || (!isFullscreen() && height > MAX_SPLIT_HEIGHT);
          if (overSplitBudget) {
            return cloneResult({
              supported: true,
              smooth: false,
              powerEfficient: false,
            });
          }
          if (isAvcType(contentType)) {
            return cloneResult({
              supported: true,
              smooth: true,
              powerEfficient: true,
            });
          }
          return info;
        });
      };
      if (typeof exportFunction === 'function') {
        mc.decodingInfo = exportFunction(wrapped, pageWin);
      } else {
        mc.decodingInfo = wrapped;
      }
    }
  } catch (_) {
    // Ignore if mediaCapabilities is unavailable.
  }

  // Stop background feed preview videos so only the main player uses a video decoder.
  function pauseFeedPreviewVideo(node) {
    if (!node || node.tagName !== 'VIDEO') return;
    try {
      if (node.closest && node.closest('#movie_player, .html5-video-player')) return;
      if (node.closest && node.closest('ytm-video-preview, #video-preview, ytm-inline-player-overlay-renderer')) {
        node.muted = true;
        node.autoplay = false;
        node.pause();
      }
    } catch (_) {
      // Ignore detached nodes.
    }
  }

  document.addEventListener(
    'play',
    function (event) {
      pauseFeedPreviewVideo(event.target);
    },
    true
  );
})();
