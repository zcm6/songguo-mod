// Host the provider's own interactive component. No native JavascriptInterface in this page.
// The app observes a bounded result, never an SMS code, phone number or challenge answer.
(() => {
  "use strict";
  const origin = "https://api.qishui.com";
  let state = "idle";
  let proof = "";
  const finish = (status, receipt) => {
    if (state !== "interactive") return;
    if (typeof receipt === "string" && receipt.length <= 512) proof = receipt;
    state = status;
  };
  const cancel = () => finish("cancelled");
  const fail = () => { if (state === "loading" || state === "interactive") state = "failed"; };
  window.songVerificationStatus = () => JSON.stringify({ state, proof });

  window.songStartVerification = payload => {
    if (state !== "idle" || location.origin !== origin) return;
    state = "loading";
    try {
      const { modern, decision, did, iid, portrait, version, aid, verifyVersion } = payload;
      const provider = { host: origin, verifyAppName: "汽水音乐" };
      const device = { aid, did, iid };
      const src = new URL(payload.scriptUrl);
      const started = Date.now();
      if (modern) {
        if (!window.React || !window.ReactDOM) return fail();
        window.ucSecondVerifyReact = window.React;
        window.ucSecondVerifyReactDom = window.ReactDOM;
        window.$$account_verify_portrait_id = portrait;
        src.searchParams.set("aid", String(aid));
        for (const key of ["verify_reason", "verify_scene"]) {
          src.searchParams.set(key, (decision.event_params || {})[key] || "");
        }
      }
      const script = document.createElement("script");
      script.charset = "utf-8";
      script.crossOrigin = "anonymous";
      script.onerror = fail;
      script.onload = () => {
        if (state !== "loading") return;
        state = "interactive";
        try {
          if (modern) {
            window.ucWebSecondVerify({
              ...decision, ...device, fun: "verify", verify_portrait_id: portrait,
              generalParams: { did, iid, device_id: did, install_id: iid, version_code: version, device_platform: "PC" },
              uc_account_verify_version: verifyVersion,
              newSecondVerifyWebOptions: provider,
              monitorTime: { startTime: started, scriptLoadStartTime: started,
                             scriptLoadEndTime: Date.now(), renderStartTime: Date.now() },
              verifyFinishCallback: result => {
                if (result && result.status === true) finish("complete");
                else cancel();
              }
            });
          } else {
            const sdk = window.verifySDK;
            sdk.initVerifyOptions({
              commonOptions: device,
              captchaOptions: { lang: "zh", region: "cn", showMode: "mask", sideSlide: "disabled", app_name: "" },
              secondVerifyWebOptions: provider
            });
            sdk.autoRender({
              verify_data: decision,
              captchaOptions: {
                successCb: () => finish("complete", typeof sdk.getCaptchaWebId === "function" ? sdk.getCaptchaWebId() : ""),
                closeCb: cancel
              },
              secondVerifyWebOptions: { scene: "4", callBack: () => finish("complete"), closeCallBack: cancel }
            });
          }
        } catch (_) { fail(); }
      };
      script.src = src.href;
      document.head.appendChild(script);
    } catch (_) { fail(); }
  };
})();
