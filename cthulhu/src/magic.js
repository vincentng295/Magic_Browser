// Magic Browser entry: generate a fingerprint and apply it, in one script.
// Kotlin (Cthulhu.kt) wraps this bundle as  (function(MV_CFG){ ... })({...json...})
// MV_CFG = { seed:int, desktop:bool, safe:bool, off:string[] }  (off = cheater names to disable, e.g. "canvas")
import {windowCheat, workerCheat} from "./cheaters/cheaterRun";
import {generateBrowser} from "./generate";
import {fill, getBrowserFromEnv} from "./browserFill";
import {initKeys, specialKeys} from "./const";
import {TEMPLATE} from "./generate/types";
import {initAttach} from "./kits/proxy";

initKeys(0);
initAttach(self);
(() => {
    const CFG = (typeof MV_CFG !== "undefined" && MV_CFG) || {};

    function cheat(browser) {
        self[specialKeys.SCOPE_BROWSER] = browser;
        const CHEAT = self.constructor.name === "Window" ? windowCheat : workerCheat;

        function run() {
            const scopeBrowser = getBrowserFromEnv();
            if (!scopeBrowser || scopeBrowser.start) return;
            fill(scopeBrowser);
            try {
                CHEAT(self, scopeBrowser, "direct");
                if (typeof document !== "undefined") {
                    document.getElementsByTagName("iframe");
                    for (let i = 0; i < self.length; i++) CHEAT(self[i], scopeBrowser, `self array [${i}]`);
                }
                scopeBrowser.status = "ok";
            } catch (e) {
                scopeBrowser.status = "err";
            }
        }

        self[specialKeys.SCOPE_CHEATER] = CHEAT;
        CHEAT.run = run;
        run();
    }

    const browser = generateBrowser(
        {
            ...TEMPLATE,
            seed: CFG.seed || 1,
            safeMode: CFG.safe === false ? 0 : 1,
            webglSafeMode: 1,
            functionTrace: 0,
            disableWorker: 0,
            factors: {canvas: -1, voice: -1, clientRect: -1, audio: -1, fonts: -1, plugins: -1, webgl: -1, webgpu: -1},
            webglInfo: {},
        },
        {userAgent: "", deviceType: CFG.desktop ? "desktop" : "mobile"}
    );
    // Magic Browser already ships its own WebRTC guard (WebRtcGuard.kt) that hides the exit IP; don't fight it.
    browser.enables = {webrtc: 0};
    (CFG.off || []).forEach((k) => { browser.enables[k] = 0; });
    cheat(browser);
})();
