(function () {
  'use strict';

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
    const ms = window.MediaSource;
    if (ms && typeof ms.isTypeSupported === 'function') {
      const origIsTypeSupported = ms.isTypeSupported.bind(ms);
      ms.isTypeSupported = function (type) {
        if (isAv1Type(type)) return false;
        return origIsTypeSupported(type);
      };
    }
  } catch (_) {
    // Ignore if MediaSource is unavailable or non-writable.
  }

  try {
    const proto = window.HTMLMediaElement && window.HTMLMediaElement.prototype;
    if (proto && typeof proto.canPlayType === 'function') {
      const origCanPlayType = proto.canPlayType;
      proto.canPlayType = function (type) {
        if (isAv1Type(type)) return '';
        return origCanPlayType.call(this, type);
      };
    }
  } catch (_) {
    // Ignore if HTMLMediaElement.prototype is non-writable.
  }

  // Guide YouTube ABR toward <=30fps and <=720p while in split pane without breaking fullscreen,
  // manual quality selection, or EME/Widevine fields (configuration, keySystemAccess).
  try {
    const mc = navigator && navigator.mediaCapabilities;
    if (mc && typeof mc.decodingInfo === 'function') {
      const origDecodingInfo = mc.decodingInfo.bind(mc);
      mc.decodingInfo = function (config) {
        const video = config && config.video;
        const contentType = video && video.contentType;
        if (isAv1Type(contentType)) {
          return Promise.resolve({
            supported: false,
            smooth: false,
            powerEfficient: false,
            configuration: config,
          });
        }
        return origDecodingInfo(config).then(function (info) {
          if (!video || !info || !info.supported) return info;
          const framerate = Number(video.framerate) || 0;
          const height = Number(video.height) || 0;
          const overSplitBudget =
            !isFullscreen() && (framerate > MAX_SPLIT_FPS || height > MAX_SPLIT_HEIGHT);
          if (overSplitBudget) {
            return Object.assign({}, info, {
              smooth: false,
              powerEfficient: false,
            });
          }
          if (isAvcType(contentType)) {
            return Object.assign({}, info, {
              smooth: true,
              powerEfficient: true,
            });
          }
          return info;
        });
      };
    }
  } catch (_) {
    // Ignore if mediaCapabilities is unavailable.
  }

  // Stop background feed preview videos so only the main player uses a video decoder.
  function pauseFeedPreviewVideo(node) {
    if (!node || node.tagName !== 'VIDEO') return;
    try {
      // Check preview containers first because m.youtube.com nests .html5-video-player inside previews.
      if (node.closest && node.closest('ytm-video-preview, #video-preview, ytm-inline-player-overlay-renderer')) {
        node.muted = true;
        node.autoplay = false;
        node.pause();
        return;
      }
      if (node.closest && node.closest('#movie_player, .html5-video-player')) return;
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
