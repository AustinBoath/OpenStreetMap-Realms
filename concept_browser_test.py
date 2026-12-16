"""Real bundled Earth + iD, with a deterministic read-only Overpass fixture."""
import os, pathlib, shutil, subprocess, tempfile, time, urllib.request
from playwright.sync_api import sync_playwright

root = pathlib.Path.cwd()
base = "http://127.0.0.1:21934"
with tempfile.TemporaryDirectory() as work, sync_playwright() as pw:
    cmd = [shutil.which("java"), "-Drealms.data="+str(root/"data"), "-Drealms.web="+str(root/"web"),
           "-cp", "out-main:dist/OpenStreetMap-Realms/lib/h2.jar", "realms.ConceptTest", work]
    proc = subprocess.Popen(cmd, env=dict(os.environ, PATH=work))
    try:
        for _ in range(600):
            if proc.poll() is not None:
                raise RuntimeError("Concept planet exited")
            try:
                urllib.request.urlopen(base+"/health", timeout=2).close()
                break
            except OSError:
                time.sleep(.25)
        chrome = pw.chromium.launch(executable_path=shutil.which("google-chrome") or shutil.which("chromium"))
        page = chrome.new_page()
        errors = []
        page.on("pageerror", lambda err: errors.append(err.stack))
        writes = []
        page.on("request", lambda req: writes.append(req.url) if req.method != "GET" else None)
        page.goto(base+"/edit/#map=18/-34.936/138.641", wait_until="domcontentloaded")
        page.wait_for_function("window.context && context.mode()?.id==='browse' && context.editableDataEnabled()")
        button = page.locator("#concept-import")
        with page.expect_response("**/concept/import?*") as result:
            button.click()
        print("Concept response", result.value.text())
        assert result.value.json()["added"] == 5
        road = "context.history().intersects(context.map().extent()).find(e=>e.tags.name==='Portrush Road')"
        page.wait_for_function(road)
        page.evaluate("""() => {
          const road = """+road+""";
          const a = new iD.osmNode({loc:[138.6408,-34.936]});
          const b = new iD.osmNode({loc:[138.6408,-34.9357]});
          const tunnel = new iD.osmWay({nodes:[a.id,b.id], tags:{highway:'proposed', proposed:'motorway', tunnel:'yes', layer:'-1'}});
          context.perform(iD.actionChangeTags(road.id,{...road.tags,lanes:'4'}),
            ...[a,b,tunnel].map(e=>iD.actionAddEntity(e)), 'Proposed tunnel');
        }""")
        button.click()
        assert "pending edits" in page.locator("#concept-message").inner_text()
        assert page.evaluate("context.history().hasChanges()")
        assert all(url.startswith(base+"/") for url in writes)
        assert not errors, errors
        page.close()
        viewer = chrome.new_page()
        viewer.on("pageerror", lambda err: print("Viewer error",err))
        viewer.goto(base+"/#map=18/-34.936/138.641",wait_until="domcontentloaded")
        viewer.locator("#directions").click()
        for term in ["Portrush Road","Portrush Road"]:
            viewer.locator("#place").fill(term)
            viewer.locator("#matches button").first.click()
        viewer.wait_for_function("document.querySelector('#journey').textContent.includes('min')")
        viewer.set_viewport_size({"width":375,"height":740})
        assert viewer.locator("#directions").bounding_box()["x"] < 340
        chrome.close()
    finally:
        proc.terminate()
        proc.wait(timeout=30)
