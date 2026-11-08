import json, sys, time, urllib.request
from selenium import webdriver
from selenium.webdriver.firefox.options import Options
from selenium.webdriver.firefox.service import Service
from selenium.webdriver.common.by import By
from selenium.webdriver.support.ui import WebDriverWait

BASE = sys.argv[1]
opts = Options(); opts.add_argument("-headless"); opts.binary_location = "/tmp/ffenv/bin/firefox"
d = webdriver.Firefox(options=opts, service=Service("/tmp/ffenv/bin/geckodriver", log_output="/tmp/gecko.log"))
d.set_window_size(1400, 900)
def wait(cond, t=40, msg=""):
    try: return WebDriverWait(d, t).until(cond)
    except Exception as e: d.save_screenshot("/tmp/e2e_fail.png"); print("TIMEOUT waiting for", msg); raise
def step(s): print("==", s, flush=True)
try:
    step("viewer page")
    d.get(BASE + "/login")
    d.find_element(By.NAME, "username").send_keys("builder"); d.find_element(By.NAME, "password").send_keys("hunter22")
    d.find_element(By.CSS_SELECTOR, "button").click()
    wait(lambda x: x.current_url.split("#")[0].rstrip("/") == BASE, msg="login redirect")
    wait(lambda x: x.find_elements(By.CSS_SELECTOR, ".leaflet-tile-loaded"), msg="leaflet tiles")
    print("   viewer logged in, leaflet tiles loaded:", len(d.find_elements(By.CSS_SELECTOR, ".leaflet-tile-loaded")))
    d.save_screenshot("/tmp/e2e_1_viewer.png")

    step("open iD")
    d.get(BASE + "/edit/")
    wait(lambda x: x.execute_script("return !!(window.context && window.context.history)"), msg="iD context")
    wait(lambda x: x.find_elements(By.CSS_SELECTOR, ".main-map"), msg="iD map")
    time.sleep(4)
    print("   iD loaded; version", d.execute_script("return iD.version"), "; hash:", d.execute_script("return location.hash"))
    bg = d.execute_script("var s=context.background().baseLayerSource(); return s && s.id")
    print("   background source:", bg)
    d.save_screenshot("/tmp/e2e_2_id_loaded.png")

    step("draw a road + building inside iD (through its own edit machinery)")
    JS = """
      var lon=%f, lat=%f;
      var n1=new iD.osmNode({loc:[lon-0.0006,lat]}), n2=new iD.osmNode({loc:[lon+0.0006,lat]});
      var road=new iD.osmWay({nodes:[n1.id,n2.id], tags:{highway:'primary', name:'Selenium Road'}});
      var b=[new iD.osmNode({loc:[lon-0.0002,lat+0.0002]}),new iD.osmNode({loc:[lon+0.0002,lat+0.0002]}),new iD.osmNode({loc:[lon+0.0002,lat+0.0005]}),new iD.osmNode({loc:[lon-0.0002,lat+0.0005]})];
      var bw=new iD.osmWay({nodes:[b[0].id,b[1].id,b[2].id,b[3].id,b[0].id], tags:{building:'yes'}});
      var acts=[n1,n2,road].concat(b,[bw]).map(function(e){return iD.actionAddEntity(e)});
      context.perform.apply(context, acts.concat(['test draw']));
      context.map().centerZoom([lon,lat],18);
    """ % (float(sys.argv[2]), float(sys.argv[3]))
    d.execute_script("window.eval(arguments[0])", JS)
    time.sleep(1.5)
    n = d.execute_script("return context.history().difference().summary().length")
    print("   iD reports", n, "pending changes")
    d.save_screenshot("/tmp/e2e_3_drawn.png")

    step("press Save -> OAuth popup")
    main = d.current_window_handle
    wait(lambda x: x.find_element(By.CSS_SELECTOR, "button.save:not(.disabled)"), msg="save button enabled")
    d.find_element(By.CSS_SELECTOR, "button.save").click()
    wait(lambda x: len(x.window_handles) > 1, msg="auth popup")
    pop = [h for h in d.window_handles if h != main][0]
    d.switch_to.window(pop)
    wait(lambda x: x.find_elements(By.NAME, "username"), msg="popup login form")
    print("   popup is:", d.current_url.split("?")[0], "| title:", d.title)
    d.find_element(By.NAME, "username").send_keys("builder"); d.find_element(By.NAME, "password").send_keys("hunter22")
    d.find_element(By.XPATH, "//form[.//input[@name='username']]//button").click()
    time.sleep(2)
    try: d.switch_to.window(main)
    except Exception: pass
    if main not in d.window_handles: print("   (popup closed itself - land.html worked)")
    d.switch_to.window(main)

    step("iD save panel: add comment, upload")
    ta = wait(lambda x: [t for t in x.find_elements(By.CSS_SELECTOR, "textarea") if t.is_displayed()][0], 30, "commit comment box")
    ta.send_keys("Built by selenium through real iD")
    time.sleep(1)
    d.save_screenshot("/tmp/e2e_4_savepanel.png")
    btn = wait(lambda x: [b for b in x.find_elements(By.CSS_SELECTOR, "button.action") if "pload" in b.text and b.is_enabled()][0], 20, "upload button")
    btn.click()
    wait(lambda x: "Thank" in x.find_element(By.CSS_SELECTOR, "body").text or x.find_elements(By.CSS_SELECTOR, ".save-success, .changeset-link"), 15, "success panel")
    print("   iD shows the upload succeeded")
    d.save_screenshot("/tmp/e2e_5_saved.png")
    time.sleep(2)
    out = {"ok": True}
except Exception as e:
    import traceback; traceback.print_exc(); out = {"ok": False}
    try: d.save_screenshot("/tmp/e2e_fail.png")
    except Exception: pass
finally:
    d.quit()
print("RESULT", json.dumps(out))
