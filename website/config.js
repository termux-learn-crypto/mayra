/* =========================================================
   Mayra website configuration
   ---------------------------------------------------------
   Edit this file, commit, and the site updates on the next
   GitHub Pages deploy. No build step.
   ========================================================= */

window.MAYRA_CONFIG = {
  repo: "termux-learn-crypto/mayra-build",

  /* The newest release asset. The page also asks the GitHub API
     for the real asset URL and swaps it in automatically. */
  downloadUrl:
    "https://github.com/termux-learn-crypto/mayra-build/releases/latest/download/mayra-debug.apk",

  /* -------------------------------------------------------
     Google AdSense
     -------------------------------------------------------
     1. Get approved at https://adsense.google.com and copy
        your publisher ID (looks like ca-pub-1234567890123456).
     2. Paste it into `client` below.
     3. Create two display ad units and paste their slot IDs
        into `slots.features` and `slots.footer`.
     4. Set `enabled: true`.
     5. Replace website/ads.txt with the line AdSense gives you:
        google.com, pub-XXXXXXXXXXXXXXXX, DIRECT, f08c47fec0942fa0
     6. Commit and push. The consent banner appears, and ads
        load only after the visitor allows them.
     ------------------------------------------------------- */
  ads: {
    enabled: false,
    client: "ca-pub-XXXXXXXXXXXXXXXX",
    slots: {
      features: "0000000000",
      footer: "0000000000"
    }
  }
};
