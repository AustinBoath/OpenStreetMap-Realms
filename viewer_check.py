import json, sys, time, base64, urllib.request
from selenium import webdriver
from selenium.webdriver.firefox.options import Options
from selenium.webdriver.firefox.service import Service
from selenium.webdriver.common.by import By
from selenium.webdriver.support.ui import WebDriverWait
BASE = sys.argv[1]
auth = {"Authorization": "Basic " + base64.b64encode(b"boss:secret1").decode()}
def api(m, p, body=None):
    r = urllib.request.Request(BASE + p, data=body.encode() if body else None, method=m, headers=auth)
    return urllib.request.urlopen(r, timeout=20).read().decode()
o = Options(); o.add_argument("-headless"); o.binary_location = "/tmp/ffenv/bin/firefox"
d = webdriver.Firefox(options=o, service=Service("/tmp/ffenv/bin/geckodriver", log_output="/tmp/gecko2.log"))
d.set_window_size(1200, 800)
try:
    d.get(BASE + "/login")
    d.find_element(By.NAME, "username").send_keys("boss"); d.find_element(By.NAME, "password").send_keys("secret1")
    d.find_element(By.CSS_SELECTOR, "button").click()
    WebDriverWait(d, 20).until(lambda x: x.find_elements(By.CSS_SELECTOR, ".leaflet-tile-loaded"))
    d.get(BASE + "/#map=13/48.8566/2.3522"); d.refresh()
    WebDriverWait(d, 20).until(lambda x: len(x.find_elements(By.CSS_SELECTOR, ".leaflet-tile-loaded")) >= 4)
    time.sleep(1.5)
    sc = d.find_elements(By.CSS_SELECTOR, ".leaflet-control-scale-line")
    print("scale bar present:", bool(sc), "|", " / ".join(x.text for x in sc))
    d.save_screenshot("/tmp/viewer_before.png")
    n0 = d.execute_script("return performance.getEntriesByType('resource').filter(function(e){return e.name.indexOf('/tiles/')>=0}).length")
    cs = int(api("PUT", "/api/0.6/changeset/create", "<osm><changeset/></osm>"))
    xml = ("<osmChange><create>"
           f"<node id='-1' lat='48.845' lon='2.33' changeset='{cs}'/><node id='-2' lat='48.870' lon='2.38' changeset='{cs}'/>"
           f"<way id='-3' changeset='{cs}'><nd ref='-1'/><nd ref='-2'/><tag k='highway' v='motorway'/><tag k='name' v='Autoroute Test'/></way>"
           "</create></osmChange>")
    t0 = time.time(); api("POST", f"/api/0.6/changeset/{cs}/upload", xml); t_up = time.time()
    seen = None
    while time.time() - t_up < 6:
        n1 = d.execute_script("return performance.getEntriesByType('resource').filter(function(e){return e.name.indexOf('/tiles/')>=0}).length")
        if n1 > n0: seen = time.time() - t_up; break
        time.sleep(0.05)
    print("browser re-requested tiles %.2f s after the save returned" % seen if seen is not None else "NO REFRESH within 6 s")
    time.sleep(1.0)
    d.save_screenshot("/tmp/viewer_after.png")
finally:
    d.quit()
