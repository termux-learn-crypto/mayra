/* =========================================================
   Mayra website behaviour
   ========================================================= */

(function () {
  "use strict";

  var cfg = window.MAYRA_CONFIG || {};
  var ads = cfg.ads || {};
  var CONSENT_KEY = "mayra-ad-consent";

  function $(sel, root) {
    return (root || document).querySelector(sel);
  }

  function $all(sel, root) {
    return Array.prototype.slice.call((root || document).querySelectorAll(sel));
  }

  /* ---------- Header ---------- */

  var header = $("#siteHeader");

  function onScroll() {
    if (!header) return;
    header.classList.toggle("scrolled", window.scrollY > 8);
  }

  window.addEventListener("scroll", onScroll, { passive: true });
  onScroll();

  /* ---------- Mobile nav ---------- */

  var navToggle = $("#navToggle");
  var navLinks = $("#navLinks");

  function closeNav() {
    if (!navLinks || !navToggle) return;
    navLinks.classList.remove("open");
    navToggle.classList.remove("open");
    navToggle.setAttribute("aria-expanded", "false");
  }

  if (navToggle && navLinks) {
    navToggle.addEventListener("click", function () {
      var open = navLinks.classList.toggle("open");
      navToggle.classList.toggle("open", open);
      navToggle.setAttribute("aria-expanded", open ? "true" : "false");
    });

    $all("a", navLinks).forEach(function (link) {
      link.addEventListener("click", closeNav);
    });

    window.addEventListener("resize", function () {
      if (window.innerWidth > 940) closeNav();
    });
  }

  /* ---------- Reveal on scroll ---------- */

  var revealItems = $all(".reveal");

  if ("IntersectionObserver" in window && revealItems.length) {
    var observer = new IntersectionObserver(
      function (entries) {
        entries.forEach(function (entry) {
          if (entry.isIntersecting) {
            entry.target.classList.add("visible");
            observer.unobserve(entry.target);
          }
        });
      },
      { rootMargin: "0px 0px -8% 0px", threshold: 0.1 }
    );

    revealItems.forEach(function (el) {
      observer.observe(el);
    });
  } else {
    revealItems.forEach(function (el) {
      el.classList.add("visible");
    });
  }

  /* ---------- Copy commands ---------- */

  function copyText(text) {
    if (navigator.clipboard && window.isSecureContext) {
      return navigator.clipboard.writeText(text);
    }

    return new Promise(function (resolve, reject) {
      var area = document.createElement("textarea");
      area.value = text;
      area.setAttribute("readonly", "");
      area.style.position = "fixed";
      area.style.opacity = "0";
      document.body.appendChild(area);
      area.select();
      try {
        document.execCommand("copy");
        resolve();
      } catch (err) {
        reject(err);
      } finally {
        document.body.removeChild(area);
      }
    });
  }

  $all("[data-copy]").forEach(function (button) {
    var hint = $(".copy-hint", button);

    button.addEventListener("click", function () {
      copyText(button.getAttribute("data-copy") || "").then(
        function () {
          button.classList.add("copied");
          if (hint) hint.textContent = "copied";
          window.setTimeout(function () {
            button.classList.remove("copied");
            if (hint) hint.textContent = "copy";
          }, 1600);
        },
        function () {
          if (hint) hint.textContent = "select";
        }
      );
    });
  });

  /* ---------- Screenshot lightbox ---------- */

  var lightbox = $("#lightbox");
  var lightboxImg = $("#lightboxImg");
  var lightboxCaption = $("#lightboxCaption");
  var lightboxClose = $("#lightboxClose");
  var lastFocused = null;

  function openLightbox(item) {
    if (!lightbox || !lightboxImg) return;
    var img = $("img", item);
    if (!img) return;

    lastFocused = document.activeElement;
    lightboxImg.src = img.currentSrc || img.src;
    lightboxImg.alt = img.alt || "";
    if (lightboxCaption) {
      lightboxCaption.textContent = item.getAttribute("data-title") || "";
    }
    lightbox.hidden = false;
    document.body.style.overflow = "hidden";
    if (lightboxClose) lightboxClose.focus();
  }

  function closeLightbox() {
    if (!lightbox) return;
    lightbox.hidden = true;
    document.body.style.overflow = "";
    if (lastFocused && lastFocused.focus) lastFocused.focus();
  }

  $all(".gallery-item").forEach(function (item) {
    item.setAttribute("tabindex", "0");
    item.setAttribute("role", "button");
    item.setAttribute("aria-label", "Open screenshot: " + (item.getAttribute("data-title") || "preview"));

    item.addEventListener("click", function () {
      openLightbox(item);
    });

    item.addEventListener("keydown", function (event) {
      if (event.key === "Enter" || event.key === " ") {
        event.preventDefault();
        openLightbox(item);
      }
    });
  });

  if (lightboxClose) lightboxClose.addEventListener("click", closeLightbox);
  if (lightbox) {
    lightbox.addEventListener("click", function (event) {
      if (event.target === lightbox) closeLightbox();
    });
  }

  document.addEventListener("keydown", function (event) {
    if (event.key === "Escape") {
      if (lightbox && !lightbox.hidden) closeLightbox();
      closeNav();
    }
  });

  /* ---------- Latest release from GitHub ---------- */

  var RELEASE_CACHE = "mayra-release-cache";
  var CACHE_MS = 10 * 60 * 1000;

  function readCache() {
    try {
      var raw = sessionStorage.getItem(RELEASE_CACHE);
      if (!raw) return null;
      var parsed = JSON.parse(raw);
      if (!parsed || !parsed.at || Date.now() - parsed.at > CACHE_MS) return null;
      return parsed.release;
    } catch (err) {
      return null;
    }
  }

  function writeCache(release) {
    try {
      sessionStorage.setItem(RELEASE_CACHE, JSON.stringify({ at: Date.now(), release: release }));
    } catch (err) {
      /* storage may be disabled */
    }
  }

  function formatSize(bytes) {
    if (!bytes) return null;
    return (bytes / (1024 * 1024)).toFixed(1) + " MB";
  }

  function formatDate(iso) {
    if (!iso) return null;
    try {
      return new Date(iso).toLocaleDateString(undefined, {
        year: "numeric",
        month: "short",
        day: "numeric"
      });
    } catch (err) {
      return null;
    }
  }

  function applyRelease(release) {
    if (!release) return;

    var assets = release.assets || [];
    var asset = null;

    for (var i = 0; i < assets.length; i++) {
      if (assets[i].name === "mayra-debug.apk") {
        asset = assets[i];
        break;
      }
    }
    if (!asset && assets.length) asset = assets[0];

    var size = asset ? formatSize(asset.size) : null;
    var date = formatDate(release.published_at);

    $all("[data-release-size]").forEach(function (el) {
      if (size) el.textContent = size;
    });

    $all("[data-release-date]").forEach(function (el) {
      if (date) el.textContent = date;
    });

    $all("[data-release-tag]").forEach(function (el) {
      if (release.tag_name) el.textContent = release.tag_name;
    });

    if (asset && asset.browser_download_url) {
      $all("[data-download]").forEach(function (link) {
        link.setAttribute("href", asset.browser_download_url);
      });
    }
  }

  function loadRelease() {
    if (!cfg.repo) return;

    var cached = readCache();
    if (cached) {
      applyRelease(cached);
      return;
    }

    fetch("https://api.github.com/repos/" + cfg.repo + "/releases/latest", {
      headers: { Accept: "application/vnd.github+json" }
    })
      .then(function (response) {
        return response.ok ? response.json() : null;
      })
      .then(function (release) {
        if (!release) return;
        writeCache(release);
        applyRelease(release);
      })
      .catch(function () {
        /* keep the static fallback */
      });
  }

  loadRelease();

  /* ---------- Google AdSense + consent ---------- */

  var ADS_SCRIPT_ID = "mayra-adsbygoogle";

  function getConsent() {
    try {
      return localStorage.getItem(CONSENT_KEY);
    } catch (err) {
      return null;
    }
  }

  function setConsent(value) {
    try {
      localStorage.setItem(CONSENT_KEY, value);
    } catch (err) {
      /* storage may be disabled */
    }
  }

  function adsConfigured() {
    return Boolean(
      ads &&
        ads.enabled &&
        ads.client &&
        ads.client.indexOf("XXXX") === -1
    );
  }

  function loadAds() {
    if (!adsConfigured()) return;

    document.body.classList.add("ads-enabled");

    if (document.getElementById(ADS_SCRIPT_ID)) return;

    var script = document.createElement("script");
    script.id = ADS_SCRIPT_ID;
    script.async = true;
    script.crossOrigin = "anonymous";
    script.src =
      "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js?client=" +
      encodeURIComponent(ads.client);

    script.addEventListener("load", function () {
      $all(".ad-slot .adsbygoogle").forEach(function (unit) {
        unit.setAttribute("data-ad-client", ads.client);

        var wrap = unit.closest(".ad-slot");
        var key = wrap ? wrap.getAttribute("data-ad-slot") : "";
        var slot = key && ads.slots ? ads.slots[key] : null;

        if (slot && slot.indexOf("0000") === -1) {
          unit.setAttribute("data-ad-slot", slot);
        }

        try {
          (window.adsbygoogle = window.adsbygoogle || []).push({});
        } catch (err) {
          /* the unit can be retried on a later page view */
        }
      });
    });

    document.head.appendChild(script);
  }

  var banner = $("#cookieBanner");
  var accept = $("#cookieAccept");
  var reject = $("#cookieReject");

  function hideBanner() {
    if (banner) banner.hidden = true;
  }

  if (adsConfigured()) {
    var consent = getConsent();

    if (consent === "granted") {
      loadAds();
    } else if (consent !== "denied") {
      if (banner) banner.hidden = false;
    }
  }

  if (accept) {
    accept.addEventListener("click", function () {
      setConsent("granted");
      hideBanner();
      loadAds();
    });
  }

  if (reject) {
    reject.addEventListener("click", function () {
      setConsent("denied");
      hideBanner();
    });
  }

  /* Used by privacy.html */
  var resetConsent = $("#resetConsent");
  if (resetConsent) {
    resetConsent.addEventListener("click", function () {
      try {
        localStorage.removeItem(CONSENT_KEY);
      } catch (err) {
        /* ignore */
      }
      window.location.reload();
    });
  }

  /* ---------- Misc ---------- */

  $all("[data-year]").forEach(function (el) {
    el.textContent = String(new Date().getFullYear());
  });
})();
