"""Exercise the packaged homepage through the real embedded HTTP server and Chrome."""
import os, pathlib, subprocess, tempfile, time, shutil, urllib.request
from playwright.sync_api import sync_playwright

root=pathlib.Path.cwd()
(root/"carto").symlink_to(root/"carto-upstream",target_is_directory=True)
java=shutil.which("java")
browser=shutil.which("google-chrome") or shutil.which("chromium")
assert java and browser
with tempfile.TemporaryDirectory() as work, sync_playwright() as pw:
    chrome=pw.chromium.launch(executable_path=browser,headless=True)
    for preview in (True,False):
        env=os.environ.copy()
        if preview:
            env['PATH']=work
        cmd=[java,'-Drealms.web='+str(root/'web'),'-cp','out-main:dist/OpenStreetMap-Realms/lib/h2.jar',
            'realms.DevServer',work+'/planet',str(21931+int(preview)),'admin','1234','OPEN','RANDOM_COUNTRY_15000_-35_3_987']
        proc=subprocess.Popen(cmd,env=env)
        try:
            base='http://127.0.0.1:'+str(21931+int(preview))
            for _ in range(100):
                if proc.poll() is not None:raise RuntimeError("Realms exited")
                try:
                    urllib.request.urlopen(base+'/health',timeout=2).close()
                    break
                except OSError:time.sleep(.25)
            page=chrome.new_page()
            errors=[]
            page.on('pageerror',lambda error:errors.append(str(error)))
            page.goto(base,wait_until='domcontentloaded')
            assert 'OpenGeofiction' in page.title()
            page.wait_for_selector('.leaflet-tile-loaded',timeout=30000)
            page.wait_for_function("document.querySelector('#carto').textContent.includes('"+('Docker CLI missing' if preview else 'Mapnik')+"')",timeout=120000)
            assert page.locator('#retry').is_visible()==preview
            assert page.locator('#edit').get_attribute('href').startswith('/edit/#map=')
            assert page.request.get(base+'/history').ok
            assert not errors,errors
            print('Homepage passed:',page.locator('#carto').inner_text())
            page.close()
        finally:
            proc.terminate()
            proc.wait(timeout=30)
            if not preview:
                for log in pathlib.Path(work).rglob('carto.log'):
                    print(log.read_text(errors='replace')[-1400:])
    chrome.close()
