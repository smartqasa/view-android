package com.smartqasa.view.provisioning

import java.util.Base64

internal fun installerCard(lab: Boolean, host: String, digest: String, qr: ByteArray): String {
    val label = if (lab) "Emulator test only" else "Dedicated device setup"
    val steps = if (lab) """
        <p>This code points to a temporary emulator test server. It cannot enroll a customer tablet.</p>
        <p>Use the verified release code for a new dedicated display.</p>
    """ else """
        <p>Only use this code on a new, authorized company tablet. It gives View Kiosk device-wide management rights.</p>
        <ol>
          <li>On the Android welcome screen, tap the same spot six times.</li>
          <li>Scan the code, connect to Wi-Fi and review Android’s management prompts.</li>
          <li>Finish setup and open View Kiosk. Connect to the home.</li>
          <li>Under Device settings, confirm that SmartQasa View Kiosk is the device owner.</li>
        </ol>
        <p>Keep a recovery plan. Removing management may require a factory reset.</p>
    """
    return """<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'">
<title>SmartQasa View Kiosk · $label</title>
<style>
body{margin:0;background:#f2efeb;color:#252727;font:17px/1.5 system-ui,sans-serif}
main{max-width:56rem;margin:6vh auto;background:#fffefa;border-radius:24px;padding:2rem}
header,footer{color:#80541c;font-weight:600}
h1{font-size:2rem;font-weight:550;line-height:1.2;margin:.4rem 0 1.2rem}
section{display:grid;grid-template-columns:1fr 1fr;gap:2rem;align-items:center}
img{width:100%;height:auto;image-rendering:pixelated}
li{margin-bottom:.6rem}footer{border-top:1px solid #ddd6cf;margin-top:1.2rem;padding-top:1rem}
code{overflow-wrap:anywhere;color:#464a49;font:14px monospace}
@media(max-width:680px){main{margin:0;padding:1.3rem}section{display:block}}
@media print{body{background:white}main{padding:0;margin:0}}
</style></head><body><main><header>SmartQasa &nbsp; / &nbsp; View Kiosk</header>
<h1>$label</h1><section>
<img alt="Android provisioning QR for $label" src="data:image/png;base64,${Base64.getEncoder().encodeToString(qr)}">
<article>$steps</article></section>
<footer>$host &nbsp; · &nbsp; APK SHA-256<br><code>$digest</code></footer>
</main></body></html>"""
}
